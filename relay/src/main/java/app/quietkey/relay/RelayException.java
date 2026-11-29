package app.quietkey.relay;

/** A refusal with an ERL1 error code; the relay sends it as an ERROR frame. */
public final class RelayException extends RuntimeException {
    public final int code;
    public RelayException(int code,String message){super(message);this.code=code;}
}
