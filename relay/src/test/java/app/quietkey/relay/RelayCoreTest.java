package app.quietkey.relay;

import static app.quietkey.relay.RelayWire.*;
import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

/** ERL2 decisions without sockets: admission, mailbox ownership, retention, quotas and saved state. */
public final class RelayCoreTest {
    final AtomicLong now=new AtomicLong(1_000_000);
    final byte[] pin=random(PIN);

    RelayCore.Session open(RelayCore core,KeyPair k){byte[] n=random(NONCE);return core.admitMailbox(core.accessCode(),k.publicKey,n,pin,k.sign(mailboxAuth(n,pin,k.publicKey)));}
    static void denied(int code,Runnable r){try{r.run();fail("Expected refusal");}catch(RelayException e){assertEquals(code,e.code);}}

    @Test public void anyoneWithTheCodeMaySendOnlyTheOwnerOfAMailboxMayCollect(){
        RelayCore core=RelayCore.inMemory(now::get);KeyPair sam=KeyPair.generate(),jo=KeyPair.generate();
        RelayCore.Session sender=core.admitSender(core.accessCode());assertNull(sender.mailbox);
        byte[] id=random(ID),blob=random(1000),joBox=mailbox(pin,jo.publicKey);
        core.put(sender,id,List.of(joBox),blob);
        RelayCore.Session s=open(core,sam),j=open(core,jo);
        assertArrayEquals(joBox,j.mailbox);
        assertTrue(core.list(s).isEmpty());
        denied(E_NOT_FOUND,()->core.get(s,id));
        denied(E_DENIED,()->core.list(sender));
        assertEquals(1,core.list(j).size());assertArrayEquals(blob,core.get(j,id));
        core.done(j,id);assertEquals(0,core.itemCount());assertEquals(0,core.totalBytes());assertEquals(0,core.mailboxCount());
    }
    @Test public void wrongCodeOrSignatureIsRefused(){
        RelayCore core=RelayCore.inMemory(now::get);KeyPair k=KeyPair.generate(),other=KeyPair.generate();
        denied(E_DENIED,()->core.admitSender(random(CODE)));
        byte[] n=random(NONCE);
        denied(E_BAD_SIGNATURE,()->core.admitMailbox(core.accessCode(),k.publicKey,n,pin,other.sign(mailboxAuth(n,pin,k.publicKey))));
        denied(E_BAD_SIGNATURE,()->core.admitMailbox(core.accessCode(),k.publicKey,n,pin,k.sign(mailboxAuth(random(NONCE),pin,k.publicKey))));
        denied(E_BAD_SIGNATURE,()->core.admitMailbox(core.accessCode(),k.publicKey,n,pin,k.sign(mailboxAuth(n,random(PIN),k.publicKey))));
    }
    @Test public void mailboxesDifferPerRelay(){
        KeyPair k=KeyPair.generate();
        assertFalse(java.util.Arrays.equals(mailbox(pin,k.publicKey),mailbox(random(PIN),k.publicKey)));
    }
    @Test public void aPackageForSeveralWaitsUntilEachHasCollected(){
        RelayCore core=RelayCore.inMemory(now::get);KeyPair a=KeyPair.generate(),b=KeyPair.generate();
        RelayCore.Session sa=open(core,a),sb=open(core,b),send=core.admitSender(core.accessCode());
        byte[] id=random(ID),blob=random(500);
        core.put(send,id,List.of(sa.mailbox,sb.mailbox),blob);
        core.put(send,id,List.of(sa.mailbox,sb.mailbox),blob); // retry: accepted once
        assertEquals(1,core.itemCount());
        denied(E_BAD_REQUEST,()->core.put(send,id,List.of(sa.mailbox),random(500)));
        core.done(sa,id);assertEquals(1,core.itemCount());denied(E_NOT_FOUND,()->core.get(sa,id));
        core.done(sb,id);assertEquals(0,core.itemCount());
    }
    @Test public void heldOnlyForTheHoldTime(){
        RelayCore core=RelayCore.inMemory(now::get);KeyPair a=KeyPair.generate();RelayCore.Session sa=open(core,a);
        core.put(core.admitSender(core.accessCode()),random(ID),List.of(sa.mailbox),random(10));
        now.addAndGet(RelayCore.DEFAULT_HOLD);core.sweep();
        assertEquals(0,core.itemCount());assertTrue(core.list(sa).isEmpty());
    }
    @Test public void quotasAndLimits()throws Exception{
        RelayCore core=new RelayCore(null,now::get,1000,1500,RelayCore.DEFAULT_HOLD);KeyPair a=KeyPair.generate(),b=KeyPair.generate();
        RelayCore.Session send=core.admitSender(core.accessCode());byte[] ma=mailbox(pin,a.publicKey),mb=mailbox(pin,b.publicKey);
        core.put(send,random(ID),List.of(ma),random(900));
        denied(E_QUOTA,()->core.put(send,random(ID),List.of(ma),random(200)));
        core.put(send,random(ID),List.of(mb),random(500));
        denied(E_FULL,()->core.put(send,random(ID),List.of(mb),random(200)));
        denied(E_BAD_REQUEST,()->core.put(send,random(ID),List.of(ma,ma),random(1)));
        denied(E_BAD_REQUEST,()->core.put(send,random(ID),List.of(),random(1)));
        denied(E_BAD_REQUEST,()->core.put(send,random(ID),List.of(ma),new byte[0]));
    }
    @Test public void longPollWakesWhenSomethingArrives()throws Exception{
        RelayCore core=RelayCore.inMemory(System::currentTimeMillis);KeyPair a=KeyPair.generate();RelayCore.Session sa=open(core,a);
        long t=System.currentTimeMillis();assertTrue(core.await(sa,200).isEmpty());assertTrue(System.currentTimeMillis()-t>=150);
        Thread put=new Thread(()->{try{Thread.sleep(200);}catch(InterruptedException ignored){}core.put(core.admitSender(core.accessCode()),random(ID),List.of(sa.mailbox),random(5));});
        put.start();t=System.currentTimeMillis();
        assertEquals(1,core.await(sa,10000).size());assertTrue(System.currentTimeMillis()-t<5000);put.join();
    }
    @Test public void accessCodeIsSavedRotatedAndReadFromAnR1State()throws Exception{
        Path dir=Files.createTempDirectory("relay-core");Path f=dir.resolve("relay-state.properties");
        RelayCore first=new RelayCore(f,now::get,1000,1000,RelayCore.DEFAULT_HOLD);byte[] code=first.accessCode();
        assertArrayEquals(code,new RelayCore(f,now::get,1000,1000,RelayCore.DEFAULT_HOLD).accessCode());
        byte[] rotated=first.newAccessCode();assertFalse(java.util.Arrays.equals(code,rotated));
        RelayCore again=new RelayCore(f,now::get,1000,1000,RelayCore.DEFAULT_HOLD);assertArrayEquals(rotated,again.accessCode());
        denied(E_DENIED,()->again.admitSender(code));
        byte[] r1=random(CODE);Files.writeString(f,"setup."+b64(r1)+"=unused\n");
        assertArrayEquals(r1,new RelayCore(f,now::get,1000,1000,RelayCore.DEFAULT_HOLD).accessCode());
        assertTrue(Files.readString(f).contains("access="+b64(r1)));
        assertFalse(Files.readString(f).contains("setup."));
    }
}
