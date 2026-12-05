package io.github.x0rro.xara;

/** A Hamlib or USB serial failure, with a message fit to show the user. */
final class RigException extends Exception {
    RigException(String message) {
        super(message);
    }
}
