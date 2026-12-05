package app.quietkey;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

/** 2.2.0: which relay a message tries first, and how members' relays are remembered. */
public final class RelayChoiceTest {
    static final String P="primaryPinAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",S="secondaryPinBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB";

    @Test public void membersRememberSeveralRelaysNewestFirst(){
        String pins=RelayChoice.add("",P);assertEquals(P,pins);
        pins=RelayChoice.add(pins,S);assertEquals(S+","+P,pins);
        assertEquals("announcing again moves it first, no duplicate",P+","+S,RelayChoice.add(pins,P));
        assertTrue(RelayChoice.on(pins,P));assertTrue(RelayChoice.on(pins,S));assertFalse(RelayChoice.on(pins,"other"));assertFalse(RelayChoice.on(null,P));
        assertTrue("a 2.1.0 entry is a single pin",RelayChoice.on(P,P));
        for(int i=0;i<10;i++)pins=RelayChoice.add(pins,"x"+i);
        assertEquals(RelayChoice.MAX_PINS,RelayChoice.split(pins).size());assertTrue(pins.startsWith("x9,"));
    }
    @Test public void primaryFirstThenTheBackup(){
        Map<String,String> peers=new HashMap<>();peers.put("sam",P+","+S);peers.put("jo",S+","+P);
        assertEquals(Arrays.asList(0,1),RelayChoice.order(Arrays.asList(P,S),Arrays.asList("sam","jo"),peers));
        assertEquals("no backup set",Collections.singletonList(0),RelayChoice.order(Arrays.asList(P,null),Arrays.asList("sam"),peers));
        assertEquals("nothing set",Collections.emptyList(),RelayChoice.order(Arrays.asList(null,null),Arrays.asList("sam"),peers));
    }
    @Test public void theRelayEveryoneIsOnGoesFirst(){
        Map<String,String> peers=new HashMap<>();peers.put("sam",S);peers.put("jo",P+","+S);
        assertEquals("Sam is only on the backup",Arrays.asList(1,0),RelayChoice.order(Arrays.asList(P,S),Arrays.asList("sam","jo"),peers));
        peers.put("sam","");
        assertEquals("no one-relay-for-all: primary, then backup",Arrays.asList(0,1),RelayChoice.order(Arrays.asList(P,S),Arrays.asList("sam","jo"),peers));
        assertTrue(RelayChoice.allOn(P,Collections.singletonList("jo"),peers));assertFalse(RelayChoice.allOn(P,Collections.emptyList(),peers));
    }
}
