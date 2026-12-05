# Winlink on an Android phone: xara + WoAD

This build of xara turns an Android phone and a radio into a Winlink station. xara is the modem
(VARA HF compatible); WoAD is the Winlink mail client. Nothing else is needed: no computer, and no
VOX. The phone talks to the radio over one USB cable.

Tested on air (40 m NVIS, RMS gateway) on a Samsung Galaxy A15 5G (Android 16) with:
- a **Yaesu FT-857D** through a **Digirig**;
- a **QRP Labs QMX** (its own USB audio and CAT).

Other radios that Hamlib supports should work, but are **not tested**.

## You need

- An Android phone (Android 10 or newer) with USB-C, and a USB-C cable to the interface.
- A radio interface: a Digirig (or another USB audio + serial interface), or a radio with built-in
  USB audio and CAT, such as the QMX.
- A General class licence (or your country's equivalent) for HF data on the band you use.
- A Winlink account (your call sign and password).

## Install

1. **xara:** install `xara-winlink.apk` from this release. Android asks you to allow installing from
   this source the first time.
2. **WoAD:** download it free from its official site, https://woad.sumusltd.com/download/

## Set up xara (once)

Open **xara**:

1. **Call sign:** your call sign.
2. **Audio in / Audio out:** your interface, for example "USB-Audio - USB Audio Device (USB)" or
   "USB-Audio - QMX Transceiver (USB)". The one-tap launcher picks these for you.
3. **PTT:** "Hamlib USB CAT (Digirig, QMX…)".
4. **Choose your radio:** search the list (FT-857, QMX, IC-7300, ...).
5. **Baud:** your radio's CAT rate, for example 38400 on the FT-857D. The QMX ignores it.
6. **Key PTT with the RTS line:**
   - **on** for a Digirig;
   - **off** for a radio whose own USB does CAT (QMX).
7. **Full speed (registered VARA license):** leave **off** unless you own a registered copy of VARA.
8. Press **Start** once. Android asks to allow xara to use the USB device: tick **Always allow**,
   then tap OK.

The defaults are the values that worked on air: TX drive −15 dB, audio latency 250 ms, PTT lead
250 ms.

## Set up WoAD (once)

1. **Settings:**
   - **Call sign:** your call, **SSID 0**. Winlink treats CALL-1 as a different mailbox.
   - **Winlink password.**
2. **Grid square:** menu → **Other → Position report**. Turn off "Update position from GPS" and
   "Update grid square from position", then type your grid in **MLS grid square**.
3. **Sessions → Add** a session:
   - **Protocol:** VARA HF.
   - **Type:** Outgoing.
   - **TNC:** TCP/IP, `127.0.0.1:8300,8301` (already the default).
   - **Bandwidth:** what the gateway lists (2300 or 2750; WoAD's default is 500).
   - **Destination call sign:** the RMS gateway.

Leave the screen with **Back** so WoAD saves the session.

## Every time

1. Connect the interface to the phone and the radio, and turn the radio on in its data mode:
   - **DIG** on the FT-857D;
   - **USB** on the QMX (it needs firmware with SSB). xara switches the QMX to USB when it connects;
     never use the QMX's **Digi** mode for VARA, since it sends only a single tone. If the QMX shows
     **two dots under the "A"** while transmitting, its audio is too low: raise xara's TX drive.
2. Tap the **Winlink** icon. It finds your radio, starts xara, and opens WoAD.
3. Set the gateway's dial frequency: in xara's **Tune** box (it sets the radio over CAT), or on the
   radio.
4. In WoAD: write your mail, then start the gateway session.

xara keeps running in the background. **Keep WoAD on screen during a session.** The current WoAD
release pauses in the background; its next release fixes this.

## Good to know

- Plugging in the radio does **not** start xara, so other radio apps (JS8Call etc.) can use the same
  interface. Start xara with the Winlink icon.
- If a gateway never answers, check:
  - that the radio is really transmitting audio (listen on another receiver);
  - the frequency;
  - and try a closer gateway.
- **Licences:**
  - xara is MIT.
  - Hamlib (`libhamlib.so`) is LGPL-2.1+; its source and rebuild script are in `hamlib/` and
    https://github.com/doodlecomms/hamlib-android.
  - WoAD is a separate app with its own licence.
