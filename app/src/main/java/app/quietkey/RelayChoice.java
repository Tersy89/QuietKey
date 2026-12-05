package app.quietkey;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 2.2.0: a primary and a secondary (backup) relay. Pure Java, so the choice can be tested on the JVM.
 * Each member's entry in Vault.relayPeers is a comma-separated list of the relay key pins their phone
 * said it collects from, most recent first (pins are base64url, so they never contain a comma). An
 * entry written by 2.1.0 is a single pin and reads unchanged.
 */
final class RelayChoice {
    private RelayChoice(){}
    /** A member may announce a primary and a backup; a few more allow for changing relays. */
    static final int MAX_PINS=4;

    /** The member's list with {@code pin} first, without duplicates, at most MAX_PINS. */
    static String add(String pins,String pin){
        LinkedHashSet<String> out=new LinkedHashSet<>();out.add(pin);
        for(String p:split(pins))if(out.size()<MAX_PINS)out.add(p);
        return String.join(",",out);
    }
    static boolean on(String pins,String pin){return pin!=null&&split(pins).contains(pin);}
    static List<String> split(String pins){
        List<String> out=new ArrayList<>();if(pins==null||pins.isEmpty())return out;
        for(String p:pins.split(","))if(!p.isEmpty()&&!out.contains(p))out.add(p);
        return out;
    }

    /**
     * The order to try this phone's relays for a message to {@code to}: {@code slotPins} holds the
     * primary's pin then the secondary's (null where none is set). The first relay everyone is on
     * comes first, preferring the primary; then any other set relay, as a fallback.
     */
    static List<Integer> order(List<String> slotPins,Collection<String> to,Map<String,String> peers){
        List<Integer> out=new ArrayList<>();
        for(int i=0;i<slotPins.size();i++)if(slotPins.get(i)!=null&&allOn(slotPins.get(i),to,peers)){out.add(i);break;}
        for(int i=0;i<slotPins.size();i++)if(slotPins.get(i)!=null&&!out.contains(i))out.add(i);
        return out;
    }
    static boolean allOn(String pin,Collection<String> to,Map<String,String> peers){
        if(pin==null||to.isEmpty())return false;
        for(String fp:to)if(!on(peers.get(fp),pin))return false;
        return true;
    }
}
