package app.quietkey.relay;

import static app.quietkey.relay.RelayWire.*;
import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.*;

/** Relay decisions without sockets: admission, queueing, deletion, expiry, removal, saved configuration. */
public final class RelayCoreTest {
    static final byte[] TLS_PIN=random(RelayWire.PIN);
    final AtomicLong now=new AtomicLong(1_000_000L);
    RelayCore core;KeyPair owner,sam,jo,mallory;byte[] group,token;

    @Before public void setup()throws Exception{
        core=RelayCore.inMemory(now::get);owner=KeyPair.generate();sam=KeyPair.generate();jo=KeyPair.generate();mallory=KeyPair.generate();
        group=groupHandle("group-friends");token=random(TOKEN);
        claim(core,owner,core.newSetupCode());
        access(1,DEFAULT_HOLD,sam,jo);
    }
    RelayCore.Session claim(RelayCore c,KeyPair admin,byte[] code)throws Exception{
        byte[] nonce=random(NONCE);return c.claim(group,admin.publicKey,code,nonce,TLS_PIN,admin.sign(claimMessage(nonce,TLS_PIN,group,admin.publicKey,code)));
    }
    RelayCore.Session auth(RelayCore c,KeyPair k,byte[] tok){
        byte[] nonce=random(NONCE);return c.authenticate(group,k.publicKey,tok,nonce,TLS_PIN,k.sign(authMessage(nonce,TLS_PIN,group,k.publicKey)));
    }
    RelayCore.Session auth(KeyPair k){return auth(core,k,null);}
    void access(long rev,long hold,KeyPair... members)throws Exception{
        List<byte[]> m=new ArrayList<>();for(KeyPair k:members)m.add(k.publicKey);
        core.access(auth(owner),AccessList.sign(owner,group,rev,hold,token,m).encode());
    }
    static void refused(int code,Runnable r){
        try{r.run();fail("Expected refusal "+code);}catch(RelayException e){assertEquals(e.getMessage(),code,e.code);}
    }
    interface Io{void run()throws Exception;}
    static void refusedIo(int code,Io r){
        try{r.run();fail("Expected refusal "+code);}catch(RelayException e){assertEquals(e.getMessage(),code,e.code);}catch(Exception e){throw new AssertionError(e);}
    }

    @Test public void claimNeedsAnUnusedCodeAndTheAdminSignature()throws Exception{
        RelayCore c=RelayCore.inMemory(now::get);byte[] code=c.newSetupCode();KeyPair a=KeyPair.generate();
        refusedIo(E_DENIED,()->claim(c,a,random(CODE)));
        byte[] nonce=random(NONCE);
        refusedIo(E_BAD_SIGNATURE,()->c.claim(group,a.publicKey,code,nonce,TLS_PIN,mallory.sign(claimMessage(nonce,TLS_PIN,group,a.publicKey,code))));
        assertEquals(ROLE_ADMIN,c.role(claim(c,a,code)));
        refusedIo(E_DENIED,()->claim(c,a,code));  // one use
        assertTrue(c.setupCodes().isEmpty());
    }

    @Test public void authenticationIsBoundToTheChallengeAndPin(){
        byte[] nonce=random(NONCE);byte[] sig=sam.sign(authMessage(nonce,TLS_PIN,group,sam.publicKey));
        refused(E_BAD_SIGNATURE,()->core.authenticate(group,sam.publicKey,null,random(NONCE),TLS_PIN,sig)); // replayed answer, new challenge
        refused(E_BAD_SIGNATURE,()->core.authenticate(group,sam.publicKey,null,nonce,random(RelayWire.PIN),sig)); // relayed to another relay
        assertEquals(ROLE_MEMBER,core.role(core.authenticate(group,sam.publicKey,null,nonce,TLS_PIN,sig)));
        refused(E_DENIED,()->auth(mallory));
        refused(E_UNKNOWN_GROUP,()->{byte[] n=random(NONCE),other=random(ID);core.authenticate(other,sam.publicKey,null,n,TLS_PIN,sam.sign(authMessage(n,TLS_PIN,other,sam.publicKey)));});
    }

    @Test public void accessListMustBeSignedByTheOwnerAndNewer()throws Exception{
        RelayCore.Session admin=auth(owner);
        refusedIo(E_BAD_SIGNATURE,()->core.access(admin,AccessList.sign(mallory,group,5,DEFAULT_HOLD,token,List.of(mallory.publicKey)).encode()));
        refusedIo(E_STALE,()->core.access(admin,AccessList.sign(owner,group,1,DEFAULT_HOLD,token,List.of(sam.publicKey)).encode()));
        refusedIo(E_DENIED,()->core.access(auth(sam),AccessList.sign(owner,group,9,DEFAULT_HOLD,token,List.of(sam.publicKey)).encode()));
        refusedIo(E_BAD_REQUEST,()->core.access(admin,AccessList.sign(owner,random(ID),9,DEFAULT_HOLD,token,List.of()).encode()));
        assertThrows(IllegalArgumentException.class,()->AccessList.sign(owner,group,9,MAX_HOLD+1,token,List.of()));
        byte[] tampered=AccessList.sign(owner,group,9,DEFAULT_HOLD,token,List.of(sam.publicKey)).encode();tampered[20]^=1;
        refusedIo(E_BAD_SIGNATURE,()->core.access(admin,tampered));
    }

    @Test public void tokenOnlyPhoneMayOnlyLeaveASmallNoteForTheOwner(){
        KeyPair newcomer=KeyPair.generate();
        refused(E_DENIED,()->auth(newcomer));
        refused(E_DENIED,()->auth(core,newcomer,random(TOKEN)));
        RelayCore.Session s=auth(core,newcomer,token);assertEquals(ROLE_LIMITED,core.role(s));
        refused(E_DENIED,()->core.put(s,random(ID),List.of(sam.mailbox()),new byte[100]));
        refused(E_TOO_LARGE,()->core.put(s,random(ID),List.of(owner.mailbox()),new byte[MAX_LIMITED_PACKAGE+1]));
        refused(E_DENIED,()->core.list(s));
        core.put(s,random(ID),List.of(owner.mailbox()),new byte[100]);
        assertEquals(1,core.list(auth(owner)).size());
        for(int i=1;i<RelayCore.MAX_LIMITED_ITEMS;i++)core.put(s,random(ID),List.of(owner.mailbox()),new byte[10]);
        refused(E_FULL,()->core.put(s,random(ID),List.of(owner.mailbox()),new byte[10]));
    }

    @Test public void eachRecipientCollectsOnceAndThePackageIsThenDeleted(){
        RelayCore.Session alex=auth(owner),s=auth(sam),j=auth(jo);byte[] id=random(ID),blob=random(5000);
        refused(E_DENIED,()->core.put(s,random(ID),List.of(mallory.mailbox()),blob)); // not registered
        refused(E_BAD_REQUEST,()->core.put(s,random(ID),List.of(jo.mailbox(),jo.mailbox()),blob));
        core.put(alex,id,List.of(sam.mailbox(),jo.mailbox()),blob);
        assertEquals(5000,core.totalBytes());
        assertEquals(1,core.list(s).size());assertArrayEquals(blob,core.get(s,id));
        core.done(s,id);
        assertTrue(core.list(s).isEmpty());refused(E_NOT_FOUND,()->core.get(s,id));
        assertEquals(1,core.itemCount());assertArrayEquals(blob,core.get(j,id));
        core.done(j,id);
        assertEquals(0,core.itemCount());assertEquals(0,core.totalBytes());
        refused(E_NOT_FOUND,()->core.get(auth(owner),id)); // the sender was never a recipient
    }

    @Test public void retriesAreAcceptedOnceAndQuotasHold()throws Exception{
        RelayCore small=new RelayCore(null,now::get,10_000,15_000);
        claim(small,owner,small.newSetupCode());
        small.access(auth(small,owner,null),AccessList.sign(owner,group,1,DEFAULT_HOLD,token,List.of(sam.publicKey,jo.publicKey)).encode());
        RelayCore.Session alex=auth(small,owner,null);byte[] id=random(ID),blob=random(6000);
        small.put(alex,id,List.of(sam.mailbox()),blob);small.put(alex,id,List.of(sam.mailbox()),blob);
        assertEquals(1,small.itemCount());assertEquals(6000,small.totalBytes());
        refused(E_BAD_REQUEST,()->small.put(alex,id,List.of(sam.mailbox()),random(6000)));
        refused(E_QUOTA,()->small.put(alex,random(ID),List.of(sam.mailbox()),random(6000)));   // Sam's mailbox would pass 10,000
        small.put(alex,random(ID),List.of(jo.mailbox()),random(6000));
        refused(E_FULL,()->small.put(alex,random(ID),List.of(jo.mailbox()),random(3500)));     // the relay would pass 15,000
    }

    @Test public void uncollectedPackagesExpireAfterTheOwnersHoldTime()throws Exception{
        access(2,MIN_HOLD,sam,jo);
        RelayCore.Session s=auth(sam);byte[] id=random(ID);
        core.put(auth(owner),id,List.of(sam.mailbox()),random(100));
        now.addAndGet(MIN_HOLD-1);assertEquals(1,core.list(s).size());
        now.addAndGet(1);core.sweep();
        assertEquals(0,core.itemCount());assertEquals(0,core.totalBytes());assertTrue(core.list(s).isEmpty());
    }

    @Test public void removingAMemberRefusesThemAndDropsTheirQueue()throws Exception{
        RelayCore.Session s=auth(sam);byte[] forJo=random(ID),forBoth=random(ID);
        core.put(s,forJo,List.of(jo.mailbox()),random(100));
        core.put(s,forBoth,List.of(jo.mailbox(),owner.mailbox()),random(200));
        RelayCore.Session j=auth(jo);
        access(2,DEFAULT_HOLD,sam);    // Jo removed
        assertEquals(-1,core.role(j));
        refused(E_DENIED,()->core.list(j));
        refused(E_DENIED,()->auth(jo));
        assertEquals(1,core.itemCount());assertEquals(200,core.totalBytes());
        assertEquals(1,core.list(auth(owner)).size());
    }

    @Test public void configurationSurvivesARestartButTheQueueDoesNot()throws Exception{
        Path dir=Files.createTempDirectory("relay-state");Path file=dir.resolve("relay-state.properties");
        RelayCore c=new RelayCore(file,now::get,RelayCore.DEFAULT_MAILBOX_QUOTA,RelayCore.DEFAULT_TOTAL_QUOTA);
        byte[] spare=c.newSetupCode();claim(c,owner,c.newSetupCode());
        c.access(auth(c,owner,null),AccessList.sign(owner,group,3,DEFAULT_HOLD,token,List.of(sam.publicKey)).encode());
        byte[] blob=random(100);c.put(auth(c,owner,null),random(ID),List.of(sam.mailbox()),blob);
        String saved=Files.readString(file);
        assertFalse("no package bytes on disk",saved.contains(b64(blob))||saved.contains(b64(Arrays.copyOf(blob,30))));
        RelayCore restarted=new RelayCore(file,now::get,RelayCore.DEFAULT_MAILBOX_QUOTA,RelayCore.DEFAULT_TOTAL_QUOTA);
        assertEquals(1,restarted.groupCount());assertEquals(1,restarted.setupCodes().size());assertArrayEquals(spare,restarted.setupCodes().get(0));
        assertEquals(ROLE_MEMBER,restarted.role(auth(restarted,sam,null)));
        assertEquals(0,restarted.itemCount());
        try(var s=Files.list(dir)){assertEquals(List.of(file),s.toList());}
    }
}
