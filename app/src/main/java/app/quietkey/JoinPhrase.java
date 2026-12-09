package app.quietkey;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;

/**
 * Remote joining by file (Signal, email, USB). A passphrase both people agreed by voice runs a
 * CPace key exchange across the two files, so neither file gives anything a passphrase guess can
 * be tested against, and someone who swaps a file gets one guess.
 *
 * Request file:    EJP2:R.base64url(Ya).QKJ4 request (public keys, readable by anyone).
 * Invitation file: EJP2:I.base64url(Yb).base64url(request tag || nonce || AES-256-GCM(QKG4 invitation)).
 *                  The request tag is the first 16 bytes of the public request hash, so an invitation for a
 *                  different request is recognised before any key is tried.
 *
 * The CPace key is an outer layer only. Inside it the QKG4 invitation is unchanged: encrypted to
 * the requester's own keys and signed by the owner (JoinProtocol). The outer layer keeps the
 * invitation from a phone whose request was made without the passphrase; it never replaces the
 * recipient encryption.
 */
public final class JoinPhrase {
    public static final String PREFIX="EJP2:",OLD_PREFIX="EJP1:";
    public static final int MIN_WORDS=4,MIN_LENGTH=16,MAX_USED=1000;
    private static final int TAG=16,HEAD=TAG+12;
    private static final String DOMAIN="Enigma/join-pake/v1";
    private static final byte[] CI=DOMAIN.getBytes(StandardCharsets.UTF_8),AD_REQUEST="request".getBytes(StandardCharsets.UTF_8),AD_INVITATION="invitation".getBytes(StandardCharsets.UTF_8);
    private JoinPhrase(){}

    /** The invitation did not open: the passphrases differ or the file was changed. The joiner's request is then cancelled. */
    public static final class WrongPhrase extends SecurityException{WrongPhrase(String message){super(message);}}

    /** Case, spacing and dashes do not matter, so "Orange tiger-harbour  nine" equals "orange tiger harbour nine". */
    public static String normalize(String phrase){return phrase==null?"":phrase.toLowerCase(Locale.ROOT).replaceAll("[\\s\\-_.,]+"," ").trim();}
    public static void requireStrong(String phrase){
        String p=normalize(phrase);
        if(p.isEmpty()||p.split(" ").length<MIN_WORDS||p.length()<MIN_LENGTH)throw new IllegalArgumentException("Use at least "+MIN_WORDS+" words and "+MIN_LENGTH+" letters, for example: orange tiger harbour nine");
    }

    /** Any Enigma joining file, including the pre-2.5 format (which is then refused with an update hint). */
    public static boolean joiningFile(String packet){String p=packet==null?"":packet.trim();return p.startsWith(PREFIX)||p.startsWith(OLD_PREFIX);}
    public static boolean isRequest(String packet){return packet!=null&&packet.trim().startsWith(PREFIX+"R.");}
    public static boolean isInvitation(String packet){return packet!=null&&packet.trim().startsWith(PREFIX+"I.");}
    /** The QKJ4 request inside a request file. Unverified: the owner needs it before any key exists. */
    public static String requestInside(String packet){return parts(packet,'R')[1];}

    /** Joiner: returns {request file to send, state to keep in the vault until the invitation arrives}. */
    public static String[] request(String phrase,String requestWire,Entropy entropy)throws Exception{
        requireStrong(phrase);String wire=requestWire.trim();byte[] sid=sid(wire),g=generator(phrase,sid),y=entropy.next32("join-pake-joiner"),state=new byte[64];
        try{byte[] ya=CPace.scalarMult(y,g);System.arraycopy(y,0,state,0,32);System.arraycopy(ya,0,state,32,32);
            return new String[]{PREFIX+"R."+Protocol.b64(ya)+"."+wire,Protocol.b64(state)};
        }finally{Arrays.fill(g,(byte)0);Arrays.fill(y,(byte)0);Arrays.fill(state,(byte)0);}
    }
    /** Owner: wraps the recipient-encrypted QKG4 invitation under the key agreed with the request's passphrase value. */
    public static String invitation(String phrase,String requestFile,String grant,Entropy entropy)throws Exception{
        requireStrong(phrase);String[] in=parts(requestFile,'R');byte[] ya=point(in[0]),sid=sid(in[1]);
        if(!grant.startsWith(JoinProtocol.INVITATION))throw new SecurityException("Invalid invitation");
        byte[] g=generator(phrase,sid),y=entropy.next32("join-pake-owner"),key=null,plain=Protocol.un64(grant.substring(JoinProtocol.INVITATION.length()));
        try{byte[] yb=CPace.scalarMult(y,g);key=key(sid,CPace.scalarMult(y,ya),ya,yb);
            byte[] nonce=Arrays.copyOf(entropy.next32("join-pake-nonce"),12),cipher=Protocol.aes(Cipher.ENCRYPT_MODE,key,nonce,aad(sid,ya,yb),plain),body=new byte[HEAD+cipher.length];
            System.arraycopy(sid,0,body,0,TAG);System.arraycopy(nonce,0,body,TAG,12);System.arraycopy(cipher,0,body,HEAD,cipher.length);
            return PREFIX+"I."+Protocol.b64(yb)+"."+Protocol.b64(body);
        }finally{Arrays.fill(g,(byte)0);Arrays.fill(y,(byte)0);if(key!=null)Arrays.fill(key,(byte)0);}
    }
    /** Joiner: opens the outer layer with the kept state and returns the QKG4 invitation, still to be verified by JoinProtocol.accept. */
    public static String open(String state,String requestWire,String invitationFile)throws Exception{
        String[] in=parts(invitationFile,'I');byte[] yb=point(in[0]),body,kept;
        if(in[1].length()>JoinProtocol.MAX_INVITATION+64)throw new SecurityException("Damaged joining file");
        try{body=Protocol.un64(in[1]);kept=Protocol.un64(state);}catch(IllegalArgumentException e){throw new SecurityException("Damaged joining file");}
        if(kept.length!=64||body.length<HEAD+16){Arrays.fill(kept,(byte)0);throw new SecurityException("Damaged joining file");}
        byte[] y=Arrays.copyOf(kept,32),ya=Arrays.copyOfRange(kept,32,64),sid=sid(requestWire.trim()),key=null;
        // Not a guess against this request, so it does not use up the one try.
        if(!MessageDigest.isEqual(Arrays.copyOf(body,TAG),Arrays.copyOf(sid,TAG))){Arrays.fill(kept,(byte)0);Arrays.fill(y,(byte)0);throw new SecurityException("This invitation answers a different request from the one waiting on this phone.");}
        try{key=key(sid,CPace.scalarMult(y,yb),ya,yb);
            return JoinProtocol.INVITATION+Protocol.b64(Protocol.aes(Cipher.DECRYPT_MODE,key,Arrays.copyOfRange(body,TAG,HEAD),aad(sid,ya,yb),Arrays.copyOfRange(body,HEAD,body.length)));
        }catch(AEADBadTagException e){throw new WrongPhrase("This invitation did not open. The passphrases did not match, or the file was changed.");
        }finally{Arrays.fill(kept,(byte)0);Arrays.fill(y,(byte)0);if(key!=null)Arrays.fill(key,(byte)0);}
    }

    /**
     * Owner: each passphrase admits one request. Returns the entry added to {@code used}, or null
     * when this exact request already holds the passphrase (sending its invitation again).
     */
    public static String claim(Map<String,String> used,String phrase,String requestId)throws Exception{
        MessageDigest sha=MessageDigest.getInstance("SHA-256");sha.update("Enigma/join-phrase-used/v1".getBytes(StandardCharsets.UTF_8));sha.update((byte)0);
        String tag=Protocol.b64(sha.digest(normalize(phrase).getBytes(StandardCharsets.UTF_8))),holder=used.get(tag);
        if(holder!=null){if(holder.equals(requestId))return null;throw new SecurityException("This passphrase was already used for another request. A passphrase works once: agree a new one with them and ask for a fresh request.");}
        if(used.size()>=MAX_USED)throw new SecurityException("Joining history full");
        used.put(tag,requestId);return tag;
    }

    private static byte[] sid(String requestWire)throws Exception{
        MessageDigest sha=MessageDigest.getInstance("SHA-256");sha.update(CI);sha.update((byte)0);return sha.digest(requestWire.getBytes(StandardCharsets.US_ASCII));
    }
    private static byte[] generator(String phrase,byte[] sid)throws Exception{
        byte[] prs=normalize(phrase).getBytes(StandardCharsets.UTF_8);try{return CPace.generator(prs,CI,sid);}finally{Arrays.fill(prs,(byte)0);}
    }
    /** AES key for the invitation's outer layer, from the 64-byte CPace session key. */
    private static byte[] key(byte[] sid,byte[] k,byte[] ya,byte[] yb)throws Exception{
        byte[] isk=CPace.sessionKey(sid,k,ya,AD_REQUEST,yb,AD_INVITATION);
        try{return Protocol.hkdf(isk,sid,(DOMAIN+"/invitation").getBytes(StandardCharsets.UTF_8));}finally{Arrays.fill(isk,(byte)0);Arrays.fill(k,(byte)0);}
    }
    private static byte[] aad(byte[] sid,byte[] ya,byte[] yb){
        byte[] label=(PREFIX+"I").getBytes(StandardCharsets.US_ASCII),out=new byte[label.length+96];
        System.arraycopy(label,0,out,0,label.length);System.arraycopy(sid,0,out,label.length,32);System.arraycopy(ya,0,out,label.length+32,32);System.arraycopy(yb,0,out,label.length+64,32);return out;
    }
    private static byte[] point(String text){
        byte[] p;try{p=Protocol.un64(text);}catch(IllegalArgumentException e){throw new SecurityException("Damaged joining file");}
        if(p.length!=32)throw new SecurityException("Damaged joining file");return p;
    }
    /** Splits "EJP2:" kind "." value "." rest into {value, rest}. */
    private static String[] parts(String packet,char kind){
        String p=packet==null?"":packet.trim();
        if(p.startsWith(OLD_PREFIX))throw new SecurityException("This joining file was made by an older Enigma (before 2.5). Update Enigma on both phones and make a new request.");
        if(!p.startsWith(PREFIX))throw new SecurityException("That is not an Enigma joining file.");
        String[] split=p.substring(PREFIX.length()).split("\\.",3);
        if(split.length!=3||split[0].length()!=1||split[1].isEmpty()||split[2].isEmpty())throw new SecurityException("Damaged joining file");
        if(split[0].charAt(0)!=kind)throw new SecurityException(kind=='R'?"That is not an Enigma joining request file.":"That is not an Enigma invitation file.");
        return new String[]{split[1],split[2]};
    }
}
