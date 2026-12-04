package app.quietkey.relay;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;

/**
 * ERL2, the Enigma relay link (stage R2): bounded frames over a pinned TLS 1.3 connection.
 *
 * The relay is an open drop box for anyone holding its join link (TLS key pin + access code). It
 * only ever carries opaque, padded Enigma (ENG6) packages, which are end-to-end encrypted and signed
 * by their sender; nothing here touches message encryption.
 * <ul>
 * <li>A <b>send</b> connection shows only the access code. The relay cannot tell who is sending
 *     (the same idea as Signal's sealed sender); it sees an IP address and the recipient mailboxes.</li>
 * <li>A <b>mailbox</b> connection also proves, with an Ed25519 signature over this connection's
 *     challenge and the relay's pin, that it holds the key its mailbox is derived from. Only that
 *     phone can list, fetch and delete what waits in its mailbox.</li>
 * </ul>
 * A mailbox ID is a hash of the relay's pin and the member's Enigma identity signing key, so every
 * group member can address it and different relays see unrelated IDs.
 *
 * Frame: type (1 byte) + body length (4 bytes, big-endian) + body.
 */
public final class RelayWire {
    private RelayWire(){}

    public static final String VERSION="ERL2";
    public static final int CHALLENGE=0x01,HELLO=0x02,WELCOME=0x04,
            PUT=0x10,ACCEPTED=0x11,WAIT=0x20,ITEMS=0x21,GET=0x22,ITEM=0x23,DONE=0x24,OK=0x25,ERROR=0x7F;
    public static final int MODE_SEND=0,MODE_MAILBOX=1;
    public static final int ID=16,KEY=32,SIG=64,NONCE=32,PIN=32,CODE=16;
    /** Largest padded package the relay accepts; Enigma content is at most 50 MiB plus headers and padding. */
    public static final int MAX_PACKAGE=64*1024*1024;
    public static final int MAX_RECIPIENTS=64,MAX_LISTED=10000,MAX_WAIT_SECONDS=30;
    public static final int MAX_PREAUTH_FRAME=4096,MAX_FRAME=MAX_PACKAGE+MAX_RECIPIENTS*ID+64;

    public static final int E_BAD_REQUEST=1,E_DENIED=2,E_NOT_FOUND=4,E_QUOTA=5,E_TOO_LARGE=6,E_BAD_SIGNATURE=8,E_FULL=9;

    private static final SecureRandom RANDOM=new SecureRandom();

    // ---------------------------------------------------------------- frames
    public static final class Frame {
        public final int type;public final byte[] body;
        public Frame(int type,byte[] body){this.type=type;this.body=body;}
    }
    public static void write(DataOutputStream out,int type,byte[] body)throws IOException{
        out.writeByte(type);out.writeInt(body.length);out.write(body);out.flush();
    }
    public static Frame read(DataInputStream in,int max)throws IOException{
        int type=in.read();if(type<0)throw new EOFException();
        int n=in.readInt();if(n<0||n>max)throw new RelayException(E_TOO_LARGE,"Frame too large");
        byte[] b=new byte[n];in.readFully(b);return new Frame(type,b);
    }

    /** Builds a frame body. */
    public static final class Out {
        private final ByteArrayOutputStream b=new ByteArrayOutputStream();
        public Out fixed(byte[] v,int n){if(v==null||v.length!=n)throw new IllegalArgumentException("Expected "+n+" bytes");b.write(v,0,n);return this;}
        public Out raw(byte[] v){b.write(v,0,v.length);return this;}
        public Out u8(int v){b.write(v);return this;}
        public Out u16(int v){b.write(v>>>8);b.write(v);return this;}
        public Out u32(int v){return raw(ByteBuffer.allocate(4).putInt(v).array());}
        public byte[] bytes(){return b.toByteArray();}
    }
    /** Reads a frame body strictly: every read is bounded and the body must be fully used. */
    public static final class In {
        private final byte[] b;private int p;
        public In(byte[] b){this.b=b;}
        private void need(int n){if(n<0||b.length-p<n)throw new RelayException(E_BAD_REQUEST,"Truncated frame");}
        public byte[] fixed(int n){need(n);byte[] v=Arrays.copyOfRange(b,p,p+n);p+=n;return v;}
        public int u8(){need(1);return b[p++]&0xff;}
        public int u16(){need(2);int v=((b[p]&0xff)<<8)|(b[p+1]&0xff);p+=2;return v;}
        public int u32(){need(4);int v=ByteBuffer.wrap(b,p,4).getInt();p+=4;return v;}
        public byte[] rest(){byte[] v=Arrays.copyOfRange(b,p,b.length);p=b.length;return v;}
        public void end(){if(p!=b.length)throw new RelayException(E_BAD_REQUEST,"Unexpected trailing data");}
    }

    // ---------------------------------------------------------------- identifiers
    public static byte[] sha256(byte[]... parts){
        try{MessageDigest d=MessageDigest.getInstance("SHA-256");for(byte[] p:parts)d.update(p);return d.digest();}
        catch(Exception e){throw new IllegalStateException(e);}
    }
    static byte[] label(String s){return (s+"\0").getBytes(StandardCharsets.UTF_8);}
    /** A member's mailbox on one relay: a hash of that relay's pin and the member's Ed25519 identity key. */
    public static byte[] mailbox(byte[] pin,byte[] identityKey){return Arrays.copyOf(sha256(label("Enigma/relay/mailbox/v2"),pin,identityKey),ID);}
    public static byte[] random(int n){byte[] b=new byte[n];RANDOM.nextBytes(b);return b;}
    public static String b64(byte[] b){return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
    public static byte[] un64(String s){return Base64.getUrlDecoder().decode(s);}

    // ---------------------------------------------------------------- Ed25519
    /** An Ed25519 key pair; used by tests and tools to act as a phone's identity signing key. */
    public static final class KeyPair {
        public final byte[] privateKey,publicKey;
        public KeyPair(byte[] privateKey){this.privateKey=privateKey.clone();this.publicKey=new Ed25519PrivateKeyParameters(privateKey,0).generatePublicKey().getEncoded();}
        public static KeyPair generate(){return new KeyPair(random(KEY));}
        public byte[] sign(byte[] message){Ed25519Signer s=new Ed25519Signer();s.init(true,new Ed25519PrivateKeyParameters(privateKey,0));s.update(message,0,message.length);return s.generateSignature();}
    }
    public static boolean verify(byte[] publicKey,byte[] message,byte[] signature){
        if(publicKey==null||publicKey.length!=KEY||signature==null||signature.length!=SIG)return false;
        try{Ed25519Signer v=new Ed25519Signer();v.init(false,new Ed25519PublicKeyParameters(publicKey,0));v.update(message,0,message.length);return v.verifySignature(signature);}
        catch(RuntimeException e){return false;}
    }
    /** Signed by a phone to open its mailbox: bound to this connection's challenge and the relay's TLS pin, and domain-separated from every other Enigma signature. */
    public static byte[] mailboxAuth(byte[] nonce,byte[] pin,byte[] identityKey){
        return new Out().raw(label("Enigma/relay/mailbox-auth/v2")).fixed(nonce,NONCE).fixed(pin,PIN).fixed(identityKey,KEY).bytes();
    }

    // ---------------------------------------------------------------- join link
    /** What the join QR carries. The host may be blank when the relay does not know its public name. */
    public static String joinLink(String host,int port,byte[] pin,byte[] code){
        return "enigma-relay:1?host="+(host==null?"":host)+"&port="+port+"&pin="+b64(pin)+"&code="+b64(code);
    }
}
