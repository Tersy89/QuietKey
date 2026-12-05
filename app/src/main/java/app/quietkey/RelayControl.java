package app.quietkey;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 2.1.0: small notes phones send each other about the relay. Each travels as an ordinary ENG6
 * package (end-to-end encrypted and hybrid-signed by its sender, like any message) with the name
 * {@link #NAME} and type {@link #MIME}, so the relay can't tell a note from a message. Notes are
 * never shown as chat messages.
 * <ul>
 * <li>{@code relay}: "I collect my messages from the relay with this key pin."</li>
 * <li>{@code got}: a delivery receipt for these message IDs.</li>
 * </ul>
 * Pure Java, no Android dependency.
 */
public final class RelayControl {
    public static final String NAME="enigma-note",MIME="application/x-enigma-note";
    public static final String RELAY="relay",GOT="got";
    public static final int MAX_IDS=200,MAX_BYTES=8192;
    public final String type;public final String pin;public final List<String> ids;

    private RelayControl(String type,String pin,List<String> ids){this.type=type;this.pin=pin;this.ids=Collections.unmodifiableList(ids);}
    public static boolean is(String name,String mime){return NAME.equals(name)&&MIME.equals(mime);}

    public static byte[] onRelay(String pinB64){check(pinB64);return (RELAY+"\n"+pinB64).getBytes(StandardCharsets.UTF_8);}
    public static byte[] got(List<String> ids){
        if(ids.isEmpty()||ids.size()>MAX_IDS)throw new IllegalArgumentException("Bad receipt");
        StringBuilder b=new StringBuilder(GOT);for(String id:ids){check(id);b.append('\n').append(id);}
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }
    /** Strict parse; anything unexpected is refused. */
    public static RelayControl parse(byte[] body){
        if(body==null||body.length>MAX_BYTES)throw new SecurityException("Invalid note");
        String[] lines=new String(body,StandardCharsets.UTF_8).split("\n",-1);
        if(lines[0].equals(RELAY)&&lines.length==2){check(lines[1]);return new RelayControl(RELAY,lines[1],new ArrayList<>());}
        if(lines[0].equals(GOT)&&lines.length>=2&&lines.length<=MAX_IDS+1){List<String> ids=new ArrayList<>();for(int i=1;i<lines.length;i++){check(lines[i]);ids.add(lines[i]);}return new RelayControl(GOT,null,ids);}
        throw new SecurityException("Invalid note");
    }
    private static void check(String v){if(v==null||!v.matches("[A-Za-z0-9_-]{16,64}"))throw new SecurityException("Invalid note");}
}
