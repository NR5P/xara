//! (tr)uSDX audio over its CAT serial port (see `crate::trusdx`). The capture and playback
//! device is the serial port: a device path, or `app` when the program embedding xara carries
//! the bytes itself, as the Android app does (Android lets apps reach USB serial adapters only
//! through its USB host API).

use std::collections::VecDeque;
use std::fs::File;
#[cfg(unix)]
use std::fs::OpenOptions;
use std::io::{self, Read, Write};
#[cfg(unix)]
use std::os::fd::AsRawFd;
#[cfg(unix)]
use std::os::unix::fs::OpenOptionsExt;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Condvar, Mutex, MutexGuard, PoisonError};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use super::{Audio, DeviceList, RATE};
use crate::trusdx::{self, BAUD, Codec};

/// The device name for a port the embedding app carries.
pub const APP: &str = "app";
/// Received audio older than this is dropped, so a radio clock running fast cannot add delay.
const MAX_QUEUED: usize = RATE as usize / 4;
const QUEUED_AFTER_DROP: usize = RATE as usize / 20;
/// How late radio audio may be before the block is filled with silence.
const JITTER: Duration = Duration::from_millis(60);
/// The radio counts as streaming while its audio is this recent.
const STREAMING: Duration = Duration::from_millis(300);
/// Without received audio for this long, ask the radio to stream again (it may have been off).
const RESTART: Duration = Duration::from_secs(2);

/// Set by the `trusdx` PTT, read by the audio: the radio is keyed in its audio stream.
static KEYED: AtomicBool = AtomicBool::new(false);

pub fn set_keyed(on: bool) {
    KEYED.store(on, Ordering::SeqCst);
}

/// CAT commands for the radio, sent between audio while it receives (keyed, a command would have
/// to interrupt the transmitted samples), and the last frequency it reported.
struct Cat {
    open: bool,
    out: Vec<u8>,
    freq: Option<u64>,
}

static CAT: Mutex<Cat> = Mutex::new(Cat { open: false, out: Vec::new(), freq: None });
static CAT_REPLY: Condvar = Condvar::new();

fn cat() -> MutexGuard<'static, Cat> {
    CAT.lock().unwrap_or_else(PoisonError::into_inner)
}

/// Tunes the (tr)uSDX to `hz` through its CAT stream and waits until it reports that frequency.
pub fn set_freq(hz: u64, wait: Duration) -> io::Result<()> {
    let mut c = cat();
    if !c.open {
        return Err(io::Error::new(io::ErrorKind::NotConnected, "the (tr)uSDX is not open"));
    }
    c.freq = None;
    c.out.extend_from_slice(trusdx::set_freq(hz).as_bytes());
    let (c, _) = CAT_REPLY.wait_timeout_while(c, wait, |c| c.freq != Some(hz)).unwrap_or_else(PoisonError::into_inner);
    match c.freq {
        Some(f) if f == hz => Ok(()),
        Some(f) => Err(io::Error::other(format!("the (tr)uSDX reports {f} Hz"))),
        None => Err(io::Error::new(io::ErrorKind::TimedOut, "the (tr)uSDX did not confirm the frequency")),
    }
}

#[derive(Default)]
struct Rx {
    codec: Codec,
    pcm: VecDeque<i16>,
    heard: Option<Instant>,
    failed: Option<String>,
}

#[derive(Default)]
struct Shared {
    rx: Mutex<Rx>,
    ready: Condvar,
    closed: AtomicBool,
}

impl Shared {
    fn lock(&self) -> MutexGuard<'_, Rx> {
        self.rx.lock().unwrap_or_else(PoisonError::into_inner)
    }

    fn receive(&self, bytes: &[u8]) {
        let mut rx = self.lock();
        let Rx { codec, pcm, heard, .. } = &mut *rx;
        let before = pcm.len();
        for reply in codec.receive(bytes, pcm) {
            if let Some(hz) = trusdx::reported_freq(&reply) {
                cat().freq = Some(hz);
                CAT_REPLY.notify_all();
            } else {
                say!("truSDX: {reply}");
            }
        }
        if pcm.len() > before {
            *heard = Some(Instant::now());
        }
        if pcm.len() > MAX_QUEUED {
            let n = pcm.len() - QUEUED_AFTER_DROP;
            pcm.drain(..n);
        }
        self.ready.notify_all();
    }

    fn fail(&self, why: String) {
        self.lock().failed.get_or_insert(why);
        self.ready.notify_all();
    }
}

/// The port as the embedding app sees it: bytes it read go to [`app_received`], and it writes
/// what [`app_take`] returns.
struct AppPort {
    to_radio: Mutex<VecDeque<u8>>,
    wanted: Condvar,
    modem: Mutex<Option<Arc<Shared>>>,
}

static APP_PORT: AppPort =
    AppPort { to_radio: Mutex::new(VecDeque::new()), wanted: Condvar::new(), modem: Mutex::new(None) };

/// Bytes the app read from the radio's serial port.
pub fn app_received(bytes: &[u8]) {
    if let Some(s) = APP_PORT.modem.lock().unwrap_or_else(PoisonError::into_inner).as_ref() {
        s.receive(bytes);
    }
}

/// The app lost the serial port; the modem stops with `why`.
pub fn app_failed(why: &str) {
    if let Some(s) = APP_PORT.modem.lock().unwrap_or_else(PoisonError::into_inner).as_ref() {
        s.fail(format!("truSDX serial port: {why}"));
    }
}

/// Up to `max` bytes for the app to write to the radio, waiting up to `wait` for some.
pub fn app_take(max: usize, wait: Duration) -> Vec<u8> {
    let q = APP_PORT.to_radio.lock().unwrap_or_else(PoisonError::into_inner);
    let (mut q, _) =
        APP_PORT.wanted.wait_timeout_while(q, wait, |q| q.is_empty()).unwrap_or_else(PoisonError::into_inner);
    let n = q.len().min(max);
    q.drain(..n).collect()
}

enum Port {
    Tty(File),
    App,
}

impl Port {
    fn write(&mut self, bytes: &[u8]) -> io::Result<()> {
        match self {
            Self::Tty(f) => f.write_all(bytes),
            Self::App => {
                APP_PORT.to_radio.lock().unwrap_or_else(PoisonError::into_inner).extend(bytes);
                APP_PORT.wanted.notify_all();
                Ok(())
            }
        }
    }
}

#[cfg(unix)]
fn termios(f: &File, path: &str) -> io::Result<()> {
    let fd = f.as_raw_fd();
    let err = |what: &str| io::Error::other(format!("{path}: {what}: {}", io::Error::last_os_error()));
    // SAFETY: fd is open, and t is a termios the calls fill in.
    unsafe {
        let mut t: libc::termios = std::mem::zeroed();
        if libc::tcgetattr(fd, &mut t) != 0 {
            return Err(err("not a serial port"));
        }
        libc::cfmakeraw(&mut t);
        t.c_cflag |= libc::CLOCAL | libc::CREAD;
        // Reads return within 100 ms, so the reader notices the port closing.
        t.c_cc[libc::VMIN] = 0;
        t.c_cc[libc::VTIME] = 1;
        if libc::cfsetspeed(&mut t, BAUD as libc::speed_t) != 0 || libc::tcsetattr(fd, libc::TCSANOW, &t) != 0 {
            return Err(err("setting 115200 8N1"));
        }
        // As the (tr)uSDX's own host software does: DTR on, RTS off.
        let (dtr, rts) = (libc::TIOCM_DTR, libc::TIOCM_RTS);
        libc::ioctl(fd, libc::TIOCMBIS as _, &dtr);
        libc::ioctl(fd, libc::TIOCMBIC as _, &rts);
    }
    Ok(())
}

fn port_name(capture: &str, playback: &str) -> io::Result<String> {
    if capture.is_empty() || (!playback.is_empty() && playback != capture) {
        return Err(io::Error::other(format!(
            "--audio trusdx: --capture and --playback are both the radio's serial port (got {capture:?} and {playback:?})"
        )));
    }
    if capture != APP && !is_serial_device(capture) {
        return Err(io::Error::other(format!("--audio trusdx: {capture:?} is not a serial device path or {APP}")));
    }
    Ok(capture.to_string())
}

#[cfg(unix)]
fn is_serial_device(s: &str) -> bool {
    s.starts_with('/')
}

#[cfg(windows)]
fn is_serial_device(s: &str) -> bool {
    crate::winserial::is_port(s)
}

#[cfg(unix)]
fn open_port(name: &str) -> io::Result<File> {
    let f = OpenOptions::new().read(true).write(true).custom_flags(libc::O_NOCTTY).open(name)?;
    termios(&f, name)?;
    Ok(f)
}

/// Reads return within 5 ms: a read and a write on one Windows handle take turns, so a long
/// read would hold up transmit audio.
#[cfg(windows)]
fn open_port(name: &str) -> io::Result<File> {
    let f = crate::winserial::open(name)?;
    crate::winserial::configure_raw(&f, BAUD, 5)
        .map_err(|e| io::Error::other(format!("{name}: setting 115200 8N1: {e}")))?;
    Ok(f)
}

pub fn check(playback: &str, _radio: bool) -> io::Result<()> {
    port_name(playback, playback).map(drop)
}

/// Serial ports that could be a (tr)uSDX: its CH340 USB-serial chip, or any USB serial port.
#[cfg(windows)]
pub fn list() -> io::Result<(DeviceList, DeviceList)> {
    let mut ports: DeviceList = crate::winserial::ports().into_iter().map(|p| (p, "serial port".to_string())).collect();
    ports.push((APP.into(), "a port the app embedding xara carries".into()));
    Ok((ports.clone(), ports))
}

#[cfg(unix)]
pub fn list() -> io::Result<(DeviceList, DeviceList)> {
    let prefixes = ["ttyUSB", "ttyACM", "cu.wchusbserial", "cu.usbserial", "cu.usbmodem"];
    let mut ports: DeviceList = std::fs::read_dir("/dev")
        .map(|d| {
            d.filter_map(Result::ok)
                .filter_map(|e| e.file_name().into_string().ok())
                .filter(|n| prefixes.iter().any(|p| n.starts_with(p)))
                .map(|n| (format!("/dev/{n}"), "serial port".to_string()))
                .collect()
        })
        .unwrap_or_default();
    ports.sort();
    ports.push((APP.into(), "a port the app embedding xara carries".into()));
    Ok((ports.clone(), ports))
}

pub struct TrusdxIo {
    shared: Arc<Shared>,
    port: Port,
    tx: Codec,
    radio: bool,
    reader: Option<JoinHandle<()>>,
    due: Option<Instant>,
    asked: Instant,
}

impl TrusdxIo {
    pub fn open(capture: &str, playback: &str, radio: bool) -> io::Result<Self> {
        let name = port_name(capture, playback)?;
        let shared = Arc::new(Shared::default());
        let (port, reader) = if name == APP {
            let mut modem = APP_PORT.modem.lock().unwrap_or_else(PoisonError::into_inner);
            if modem.is_some() {
                return Err(io::Error::other("the app's truSDX port is already in use"));
            }
            *modem = Some(shared.clone());
            APP_PORT.to_radio.lock().unwrap_or_else(PoisonError::into_inner).clear();
            (Port::App, None)
        } else {
            let f = open_port(&name)?;
            let (mut r, s) = (f.try_clone()?, shared.clone());
            let reader = thread::Builder::new().name("trusdx".into()).spawn(move || {
                let mut buf = [0u8; 1024];
                while !s.closed.load(Ordering::SeqCst) {
                    match r.read(&mut buf) {
                        Ok(n) => s.receive(&buf[..n]),
                        Err(e) if e.kind() == io::ErrorKind::Interrupted => {}
                        Err(e) => return s.fail(format!("{name}: {e}")),
                    }
                }
            })?;
            (Port::Tty(f), Some(reader))
        };
        set_keyed(false);
        let mut io = Self { shared, port, tx: Codec::new(), radio, reader, due: None, asked: Instant::now() };
        io.port.write(trusdx::START)?;
        *cat() = Cat { open: radio, out: Vec::new(), freq: None };
        Ok(io)
    }

    pub fn open_capture(capture: &str) -> io::Result<Self> {
        Self::open(capture, capture, false)
    }
}

impl Audio for TrusdxIo {
    /// Radio audio as it comes; when the radio sends none (before it starts streaming, and
    /// while it transmits), silence at the wall clock's pace, so the modem keeps time.
    fn read(&mut self, x: &mut [i16]) -> io::Result<()> {
        let block = Duration::from_secs_f64(x.len() as f64 / f64::from(RATE));
        let now = Instant::now();
        // Blocks fall due on a steady clock, restarted only when far off it.
        let due = match self.due {
            Some(d) if d + STREAMING > now && d < now + STREAMING => d + block,
            _ => now + block,
        };
        self.due = Some(due);
        let mut rx = self.shared.lock();
        // A keyed radio sends no audio, so then there is nothing to wait for.
        let keyed = self.tx.keyed() || KEYED.load(Ordering::SeqCst);
        let streaming = !keyed && rx.heard.is_some_and(|t| now.duration_since(t) < STREAMING);
        let until = if streaming { due + JITTER } else { due };
        while rx.pcm.len() < x.len() && rx.failed.is_none() {
            let Some(left) = until.checked_duration_since(Instant::now()) else { break };
            rx = self.shared.ready.wait_timeout(rx, left).unwrap_or_else(PoisonError::into_inner).0;
        }
        if let Some(why) = &rx.failed {
            return Err(io::Error::other(why.clone()));
        }
        let n = rx.pcm.len().min(x.len());
        for (o, s) in x.iter_mut().zip(rx.pcm.drain(..n).chain(std::iter::repeat(0))) {
            *o = s;
        }
        let quiet = rx.heard.is_none_or(|t| t.elapsed() > RESTART);
        drop(rx);
        if quiet && !keyed && self.asked.elapsed() > RESTART {
            self.asked = Instant::now();
            self.port.write(trusdx::REARM)?;
        }
        if !keyed {
            let out = std::mem::take(&mut cat().out);
            if !out.is_empty() {
                self.port.write(&out)?;
            }
        }
        Ok(())
    }

    /// Keys the radio when PTT is on, or as soon as there is audio to send: the PTT thread sets
    /// [`KEYED`] a little after the modem starts a frame, and the radio keys in this same stream,
    /// so waiting for it would cut the frame's start. The modem mutes its output when PTT is
    /// forced off, so the watchdog still unkeys.
    fn write(&mut self, x: &[i16]) -> io::Result<()> {
        if !self.radio {
            return Ok(());
        }
        let keyed = KEYED.load(Ordering::SeqCst) || x.iter().any(|&s| s != 0);
        let bytes = self.tx.send(x, keyed);
        if bytes.is_empty() { Ok(()) } else { self.port.write(&bytes) }
    }
}

impl Drop for TrusdxIo {
    fn drop(&mut self) {
        set_keyed(false);
        cat().open = false;
        CAT_REPLY.notify_all();
        let _ = self.port.write(trusdx::STOP);
        self.shared.closed.store(true, Ordering::SeqCst);
        if let Port::App = self.port {
            *APP_PORT.modem.lock().unwrap_or_else(PoisonError::into_inner) = None;
        }
        if let Some(r) = self.reader.take() {
            let _ = r.join();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_port_is_one_device_for_capture_and_playback() {
        let (a, b) = if cfg!(windows) { ("COM3", "COM4") } else { ("/dev/ttyUSB0", "/dev/ttyUSB1") };
        assert!(port_name(a, a).is_ok());
        assert!(port_name(a, "").is_ok());
        assert!(port_name(APP, APP).is_ok());
        assert!(port_name(a, b).is_err());
        assert!(port_name("default", "default").is_err());
    }

    /// The app's side of the port, end to end: it asks the radio to stream, hears its audio,
    /// keys and unkeys it in the stream, and leaves it unkeyed and quiet when closed.
    #[test]
    fn app_port_round_trip() {
        let mut io = TrusdxIo::open(APP, APP, true).unwrap();
        assert!(TrusdxIo::open(APP, APP, true).is_err());
        assert_eq!(app_take(64, Duration::ZERO), trusdx::START);
        let mut stream = b"UA2;US".to_vec();
        stream.extend(std::iter::repeat_n(0xC0u8, trusdx::RX_RATE as usize / 10));
        app_received(&stream);
        let mut x = [0i16; super::super::BLOCK];
        io.read(&mut x).unwrap();
        assert!(x[200..].iter().all(|&s| s > 12000), "{:?}", &x[200..210]);

        let quiet = [0i16; super::super::BLOCK];
        io.write(&quiet).unwrap();
        assert!(app_take(4096, Duration::ZERO).is_empty(), "nothing is sent unkeyed");
        set_keyed(true);
        io.write(&quiet).unwrap();
        io.write(&x).unwrap();
        let sent = app_take(4096, Duration::ZERO);
        assert!(sent.starts_with(b"TX0;") && sent.len() > 100);
        set_keyed(false);
        io.write(&quiet).unwrap();
        assert_eq!(app_take(4096, Duration::ZERO), trusdx::UNKEY);
        // Audio before PTT is on keys the radio at once, so no frame loses its start.
        io.write(&x).unwrap();
        assert!(app_take(4096, Duration::ZERO).starts_with(b"TX0;"));
        io.write(&quiet).unwrap();
        assert_eq!(app_take(4096, Duration::ZERO), trusdx::UNKEY);

        // Tuning: the command goes out between received audio, and the radio's FA reply confirms it.
        let tune = thread::spawn(|| set_freq(7_100_500, Duration::from_secs(2)));
        let mut sent = Vec::new();
        for _ in 0..50 {
            io.read(&mut x).unwrap();
            sent.extend(app_take(4096, Duration::ZERO));
            if sent.ends_with(b"FA;") {
                break;
            }
        }
        assert_eq!(sent, trusdx::set_freq(7_100_500).as_bytes());
        app_received(b";FA00007100500;US\x80\x80");
        assert!(tune.join().unwrap().is_ok());
        // No reply: the tune fails, so the modem does not call.
        let e = set_freq(7_099_800, Duration::from_millis(100)).unwrap_err();
        assert_eq!(e.kind(), io::ErrorKind::TimedOut);
        io.read(&mut x).unwrap();
        app_take(4096, Duration::ZERO);
        // Nothing is slipped into a transmission.
        set_keyed(true);
        io.write(&x).unwrap();
        let tune = thread::spawn(|| set_freq(7_100_000, Duration::from_millis(150)));
        thread::sleep(Duration::from_millis(30));
        io.read(&mut x).unwrap();
        assert!(!app_take(4096, Duration::ZERO).windows(2).any(|w| w == b"FA"), "no CAT while keyed");
        assert!(tune.join().unwrap().is_err());
        set_keyed(false);
        io.write(&quiet).unwrap();
        cat().out.clear();
        app_take(4096, Duration::ZERO);

        // A block with no radio audio is silence, on time.
        let t = Instant::now();
        for _ in 0..20 {
            io.read(&mut x).unwrap();
        }
        assert!(x.iter().all(|&s| s == 0));
        let took = t.elapsed();
        assert!(took > Duration::from_millis(100) && took < Duration::from_millis(400), "{took:?}");

        app_failed("unplugged");
        assert!(io.read(&mut x).is_err_and(|e| e.to_string().contains("unplugged")));
        drop(io);
        assert_eq!(app_take(64, Duration::ZERO), trusdx::STOP);
        assert!(TrusdxIo::open(APP, APP, true).is_ok(), "free again once closed");
    }
}
