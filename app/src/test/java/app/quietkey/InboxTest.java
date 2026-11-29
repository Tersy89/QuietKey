package app.quietkey;

import org.junit.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import static org.junit.Assert.*;

public final class InboxTest {
    private static MessageRecord record(String id,String group,String sender,String recipient,String name,long created,boolean outgoing){
        return new MessageRecord(id,group,sender,recipient,"file",UUID.randomUUID()+".plain",name,Inbox.TEXT_NAME.equals(name)?Inbox.TEXT_MIME:"application/pdf","",created,0,outgoing,false);
    }
    private static MessageRecord msg(String id,String sender,List<String> to,boolean everyone,boolean outgoing,long created,String route){
        return new MessageRecord(id,"g1",sender,to,"file",UUID.randomUUID()+".plain",Inbox.TEXT_NAME,Inbox.TEXT_MIME,"",created,0,outgoing,false,everyone,null,route);
    }
    /** 2.0.0: group chat, direct and small chats are separate threads, whichever way each message travelled. */
    @Test public void conversationsSeparateGroupDirectAndSmallChats(){
        List<MessageRecord> history=Arrays.asList(
            msg("1","me",Arrays.asList("bob","carol"),true,true,100,MessageRecord.ROUTE_SIGNAL),
            msg("2","bob",Arrays.asList("me","carol"),true,false,200,MessageRecord.ROUTE_FILE),
            msg("3","me",Collections.singletonList("bob"),false,true,300,MessageRecord.ROUTE_EMAIL),
            msg("4","bob",Collections.singletonList("me"),false,false,400,MessageRecord.ROUTE_TEXT),
            msg("5","bob",Arrays.asList("me","carol"),false,false,500,MessageRecord.ROUTE_FILE),
            msg("6","me",Arrays.asList("carol","bob"),false,true,600,MessageRecord.ROUTE_SHARE),
            record("7","g1","carol","me",Inbox.TEXT_NAME,50,false));      // written by 1.x: one recipient
        List<Inbox.Chat> chats=Inbox.chats(history,"me");
        assertEquals(4,chats.size());
        assertEquals("bob,carol",chats.get(0).key);assertEquals(Arrays.asList("5","6"),ids(chats.get(0).items));assertFalse(chats.get(0).everyone);assertFalse(chats.get(0).direct());
        assertEquals("bob",chats.get(1).key);assertTrue(chats.get(1).direct());assertEquals(Arrays.asList("3","4"),ids(chats.get(1).items));
        assertEquals(Inbox.EVERYONE,chats.get(2).key);assertTrue(chats.get(2).everyone);assertEquals(Arrays.asList("1","2"),ids(chats.get(2).items));
        assertEquals("carol",chats.get(3).key);
        assertEquals(Arrays.asList("1","2"),ids(Inbox.thread(history,"g1",Inbox.EVERYONE,"me")));
        assertEquals(Arrays.asList("5","6"),ids(Inbox.thread(history,"g1",Inbox.key(Arrays.asList("carol","bob"),false),"me")));
        assertEquals(Arrays.asList("bob","carol"),Inbox.people("bob,carol"));assertTrue(Inbox.people(Inbox.EVERYONE).isEmpty());
        // The other side of the same direct chat sees it under "me".
        assertEquals("me",Inbox.key(msg("3","me",Collections.singletonList("bob"),false,false,300,MessageRecord.ROUTE_EMAIL),"bob"));
    }
    @Test public void mentionsAreShownWithEachReadersOwnNames(){
        String typed="Hi @Sam and @Jo, bring chairs";List<int[]> ranges=Arrays.asList(new int[]{3,7},new int[]{12,15});
        String body=Inbox.encode(typed,ranges);assertEquals("Hi ￼ and ￼, bring chairs",body);
        Map<String,String> names=new HashMap<>();names.put("s1","Samantha");names.put("j1","You");
        Inbox.Shown shown=Inbox.show(body,Arrays.asList("s1","j1"),names::get);
        assertEquals("Hi @Samantha and @You, bring chairs",shown.text);
        assertArrayEquals(new int[]{3,12},shown.ranges.get(0));assertEquals("@You",shown.text.substring(shown.ranges.get(1)[0],shown.ranges.get(1)[1]));assertEquals(Arrays.asList("s1","j1"),shown.who);
        assertEquals("@? hello",Inbox.show(SealedProtocol.MENTION+" hello",Collections.emptyList(),names::get).text);
        assertThrows(IllegalArgumentException.class,()->Inbox.encode(typed,Arrays.asList(new int[]{3,7},new int[]{5,9})));
        MessageRecord m=new MessageRecord("1","g","bob",Arrays.asList("me","carol"),"file",UUID.randomUUID()+".plain",Inbox.TEXT_NAME,Inbox.TEXT_MIME,"",1,0,false,false,true,Collections.singletonList("me"),"");
        assertTrue(Inbox.mentions(m,"me"));assertFalse(Inbox.mentions(m,"carol"));
    }
    private static List<String> ids(List<MessageRecord> records){List<String> out=new ArrayList<>();for(MessageRecord r:records)out.add(r.id);return out;}
    @Test public void labelsAndPreviewLimits(){
        assertEquals("Message",Inbox.label(record("1","g","a","b",Inbox.TEXT_NAME,1,false)));
        assertEquals("holiday.jpg",Inbox.label(record("1","g","a","b","holiday.jpg",1,false)));
        assertEquals("Message",Inbox.label(new MessageRecord("1","g","a","b","file",UUID.randomUUID()+".plain",Inbox.TEXT_NAME,Inbox.TEXT_MIME,"",1,0,false,false)));
        assertEquals("Message (view once)",Inbox.label(new MessageRecord("2","g","a","b","once","",Inbox.TEXT_NAME,Inbox.TEXT_MIME,"",1,0,false,false)));
        assertEquals(Inbox.IMAGE,Inbox.preview("image/jpeg","x.jpg",1000));
        assertEquals(Inbox.OTHER,Inbox.preview("image/jpeg","x.jpg",Inbox.IMAGE_PREVIEW+1));
        assertEquals(Inbox.OTHER,Inbox.preview("image/svg+xml","x.svg",1000));
        assertEquals(Inbox.TEXT,Inbox.preview("text/plain","notes",10));
        assertEquals(Inbox.TEXT,Inbox.preview("application/octet-stream","notes.TXT",10));
        assertEquals(Inbox.OTHER,Inbox.preview("text/plain","big.txt",Inbox.TEXT_PREVIEW+1));
        assertEquals(Inbox.OTHER,Inbox.preview("application/pdf","x.pdf",10));
        assertEquals(Inbox.OTHER,Inbox.preview(null,null,10));
        assertTrue(Inbox.typed(Inbox.TEXT_NAME,Inbox.TEXT_MIME));assertFalse(Inbox.typed("message.txt","application/octet-stream"));
    }
    /** A typed message is sent as a .enigma package; the recipient gets exactly the text, and its name/type mark it as a message. */
    @Test public void typedMessageTravelsAsEnigmaPackage()throws Exception{
        TestDevice a=new TestDevice(),b=new TestDevice();long now=System.currentTimeMillis();
        Protocol.Group group=JoinProtocol.create("Chat","A",a.id,a.pools,TestDevice.E);
        String request=JoinProtocol.request(b.id,b.pools,TestDevice.E,"B");Protocol.Group receiver=JoinProtocol.accept(JoinProtocol.invite(group,JoinProtocol.parseRequest(request),a.id,a.pools,TestDevice.E),request,b.id,b.pools);
        String text="Héllo 👋\nsee you at 6";
        byte[] packet=SealedProtocol.seal(group,a.id,a.pools.backup(a.id,TestDevice.E,now),Collections.singletonList(new SealedProtocol.Recipient(b.id.publicKey,a.pools.theirBackup(b.fp),a.pools.take(b.fp),null)),
            new SealedProtocol.Content(Inbox.TEXT_NAME,Inbox.TEXT_MIME,text.getBytes(StandardCharsets.UTF_8),0,false),JoinProtocol.carrier(group),TestDevice.E);
        assertEquals(receiver.id,SealedProtocol.groupOf(SealedProtocol.fromText(SealedProtocol.toText(packet).replaceAll("(.{60})","$1\n"))));
        SealedProtocol.Opened o=SealedProtocol.open(receiver,b.id,b.pools,packet);
        assertTrue(Inbox.typed(o.name,o.mime));assertEquals(Inbox.TEXT,Inbox.preview(o.mime,o.name,o.body.length));assertEquals(a.fp,o.sender);assertEquals(text,new String(o.body,StandardCharsets.UTF_8));
    }
}
