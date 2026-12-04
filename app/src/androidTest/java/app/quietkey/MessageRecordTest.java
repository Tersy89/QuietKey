package app.quietkey;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.*;
import static org.junit.Assert.*;

/**
 * 2.0.0 history records on Android's org.json (not available to the JVM tests). Safe on any device:
 * no vault, keys or files are touched.
 */
@RunWith(AndroidJUnit4.class)
public final class MessageRecordTest {
    private static final String PAYLOAD="0b4f6a52-6c1e-4b8e-9a51-1f0c9a7d2e11.plain";

    /** A record exactly as 1.1.0 saved it reads as a one-recipient message (a direct chat). */
    @Test public void recordsSavedBy11StillRead()throws Exception{
        JSONObject old=new JSONObject();old.put("id","abc/bob");old.put("group","g");old.put("sender","me");old.put("recipient","bob");old.put("kind","file");old.put("payload",PAYLOAD);
        old.put("name",Inbox.TEXT_NAME);old.put("mime",Inbox.TEXT_MIME);old.put("packet","");old.put("created",5L);old.put("expires",0L);old.put("outgoing",true);old.put("reduced",false);
        MessageRecord r=MessageRecord.read(old);
        assertEquals(Collections.singletonList("bob"),r.to);assertFalse(r.everyone);assertTrue(r.mentions.isEmpty());assertEquals("",r.route);assertTrue("1.x records count as sent",r.confirmed);
        assertEquals("bob",Inbox.key(r,"me"));
    }
    @Test public void newFieldsSurviveSaving()throws Exception{
        MessageRecord r=new MessageRecord("id1","g","bob",Arrays.asList("me","carol"),"file",PAYLOAD,Inbox.TEXT_NAME,Inbox.TEXT_MIME,"",7,0,false,true,true,Collections.singletonList("me"),MessageRecord.ROUTE_SIGNAL);
        MessageRecord back=MessageRecord.read(new JSONObject(r.json().toString()));
        assertEquals(r.to,back.to);assertTrue(back.everyone);assertEquals(r.mentions,back.mentions);assertEquals(MessageRecord.ROUTE_SIGNAL,back.route);assertTrue(back.reduced);
        assertEquals(Inbox.EVERYONE,Inbox.key(back,"me"));
        assertEquals(MessageRecord.ROUTE_EMAIL,back.withRoute(MessageRecord.ROUTE_EMAIL).route);assertTrue(back.confirmed);
        MessageRecord waiting=r.with(MessageRecord.ROUTE_SIGNAL,false);assertFalse(MessageRecord.read(new JSONObject(waiting.json().toString())).confirmed);
        assertTrue("older records have no receipts",back.delivered.isEmpty());
        MessageRecord got=r.with(MessageRecord.ROUTE_RELAY,true).deliveredTo("carol").deliveredTo("carol").deliveredTo("mallory");
        MessageRecord saved=MessageRecord.read(new JSONObject(got.json().toString()));
        assertEquals("2.1.0 receipts survive saving; only recipients count, once",Collections.singletonList("carol"),saved.delivered);
        assertEquals(MessageRecord.ROUTE_RELAY,saved.route);assertEquals(saved.delivered,saved.with(MessageRecord.ROUTE_RELAY,true).delivered);
    }
}
