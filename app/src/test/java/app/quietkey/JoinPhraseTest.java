package app.quietkey;

import org.junit.*;
import java.util.*;
import static org.junit.Assert.*;

/** Remote joining by file (2.5.0): a CPace exchange keyed by the passphrase wraps the QKG4 invitation; one try, chosen lifetime, one use. */
public final class JoinPhraseTest {
    private static final String PHRASE="Orange tiger-harbour  nine";
    private TestDevice owner,friend,mallory;private Protocol.Group group;
    private final Set<String> used=new HashSet<>();private final Map<String,String> pending=new HashMap<>();private final Map<String,JoiningFlow.Invitation> cache=new HashMap<>();

    @Before public void setup()throws Exception{
        owner=new TestDevice();friend=new TestDevice();mallory=new TestDevice();
        group=JoinProtocol.create("Friends","Chris",owner.id,owner.pools,TestDevice.E);
    }
    private String fileRequest(TestDevice d,String name)throws Exception{return JoinProtocol.request(d.id,d.pools,TestDevice.E,name,JoinProtocol.FILE_WINDOW);}
    private String invite(String requestFile,String phrase)throws Exception{
        return JoinPhrase.invitation(phrase,requestFile,JoiningFlow.invite(group,JoinPhrase.requestInside(requestFile),owner.id,owner.pools,TestDevice.E,used,pending,cache),TestDevice.E);
    }
    private static String flip(String text,int index){char c=text.charAt(index);return text.substring(0,index)+(c=='A'?'B':'A')+text.substring(index+1);}

    @Test public void fullRemoteExchangeJoinsWithMatchingPassphrase()throws Exception{
        String request=fileRequest(friend,"Sam");String[] made=JoinPhrase.request(PHRASE,request,TestDevice.E);
        assertTrue(JoinPhrase.isRequest(made[0]));assertEquals(request,JoinPhrase.requestInside(made[0]));
        // Owner: types the phrase in a different spelling and sends the wrapped invitation.
        String grant=JoiningFlow.invite(group,JoinPhrase.requestInside(made[0]),owner.id,owner.pools,TestDevice.E,used,pending,cache);
        String file=JoinPhrase.invitation("orange tiger harbour nine",made[0],grant,TestDevice.E);
        assertTrue(JoinPhrase.isInvitation(file));assertFalse(file.contains(grant.substring(JoinProtocol.INVITATION.length())));
        // Friend: opens with the kept state, then the unchanged recipient-encrypted invitation.
        String opened=JoinPhrase.open(made[1],request,file);assertEquals(grant,opened);
        Protocol.Group joined=JoinProtocol.accept(opened,request,friend.id,friend.pools);
        assertEquals(group.id,joined.id);assertEquals(2,joined.members.size());assertTrue(group.members.containsKey(friend.fp));
    }
    @Test public void wrongPassphraseOnEitherSideDoesNotOpen()throws Exception{
        String request=fileRequest(friend,"Sam");String[] made=JoinPhrase.request(PHRASE,request,TestDevice.E);
        String file=invite(made[0],"orange tiger harbour ten");
        assertThrows(JoinPhrase.WrongPhrase.class,()->JoinPhrase.open(made[1],request,file));
    }
    @Test public void swappedRequestGetsNothingWithoutThePassphrase()throws Exception{
        String request=fileRequest(friend,"Sam");String[] made=JoinPhrase.request(PHRASE,request,TestDevice.E);
        // Mallory replaces the whole file with her own, guessing the passphrase wrongly: the owner's invitation does not open for her.
        String hers=fileRequest(mallory,"Sam");String[] guess=JoinPhrase.request("orange tiger harbour ten",hers,TestDevice.E);
        String toMallory=invite(guess[0],PHRASE);
        assertThrows(JoinPhrase.WrongPhrase.class,()->JoinPhrase.open(guess[1],hers,toMallory));
        // Keeping the friend's passphrase value but swapping in her own keys fails too: she has no scalar for it, and the friend's state is bound to the friend's request.
        String mixed=made[0].substring(0,made[0].lastIndexOf('.')+1)+fileRequest(mallory,"Sam");
        String toMixed=JoinPhrase.invitation(PHRASE,mixed,JoiningFlow.invite(JoinProtocol.create("Other","Chris",owner.id,owner.pools,TestDevice.E),JoinPhrase.requestInside(mixed),owner.id,owner.pools,TestDevice.E,used,pending,cache),TestDevice.E);
        assertThrows(SecurityException.class,()->JoinPhrase.open(made[1],request,toMixed));
        assertThrows(SecurityException.class,()->JoinPhrase.open(guess[1],hers,toMixed));
    }
    @Test public void interceptedInvitationNeedsTheJoinersOwnState()throws Exception{
        String request=fileRequest(friend,"Sam");String[] made=JoinPhrase.request(PHRASE,request,TestDevice.E);String file=invite(made[0],PHRASE);
        // Someone who knows the passphrase and both files still lacks the joiner's secret scalar.
        String[] other=JoinPhrase.request(PHRASE,request,TestDevice.E);
        assertThrows(JoinPhrase.WrongPhrase.class,()->JoinPhrase.open(other[1],request,file));
    }
    @Test public void invitationForAnEarlierRequestDoesNotUseUpTheTry()throws Exception{
        String first=fileRequest(friend,"Sam");String[] old=JoinPhrase.request(PHRASE,first,TestDevice.E);String file=invite(old[0],PHRASE);
        String second=fileRequest(friend,"Sam");String[] fresh=JoinPhrase.request("purple tiger harbour nine",second,TestDevice.E);
        try{JoinPhrase.open(fresh[1],second,file);fail();}catch(JoinPhrase.WrongPhrase e){fail("an old invitation must not count as a guess");}catch(SecurityException expected){}
    }
    @Test public void changedInvitationIsRefused()throws Exception{
        String request=fileRequest(friend,"Sam");String[] made=JoinPhrase.request(PHRASE,request,TestDevice.E);String file=invite(made[0],PHRASE);
        int second=file.indexOf('.',JoinPhrase.PREFIX.length()+2);
        assertThrows(SecurityException.class,()->JoinPhrase.open(made[1],request,flip(file,JoinPhrase.PREFIX.length()+4)));
        assertThrows(JoinPhrase.WrongPhrase.class,()->JoinPhrase.open(made[1],request,flip(file,second+30)));
        // A changed request tag reads as "another request" and is not counted as a wrong passphrase.
        try{JoinPhrase.open(made[1],request,flip(file,second+3));fail();}catch(JoinPhrase.WrongPhrase e){fail("another request must not count as a guess");}catch(SecurityException expected){assertTrue(expected.getMessage().contains("different request"));}
        assertThrows(JoinPhrase.WrongPhrase.class,()->JoinPhrase.open(made[1],request,flip(file,file.length()-3)));
        // A low-order point in place of the owner's value is refused as malformed, not counted as a wrong passphrase.
        String low=JoinPhrase.PREFIX+"I."+Protocol.b64(new byte[32])+file.substring(second);
        try{JoinPhrase.open(made[1],request,low);fail();}catch(JoinPhrase.WrongPhrase e){fail("low-order point must not count as a guess");}catch(SecurityException expected){}
        assertEquals(JoiningFlow.invite(group,request,owner.id,owner.pools,TestDevice.E,used,pending,cache),JoinPhrase.open(made[1],request,file));
    }
    @Test public void requestFilesGiveNothingToTestAGuessAgainst()throws Exception{
        String request=fileRequest(friend,"Sam");
        String a=JoinPhrase.request(PHRASE,request,TestDevice.E)[0],b=JoinPhrase.request(PHRASE,request,TestDevice.E)[0];
        // The passphrase value is fresh each time, 32 bytes, and the rest of the file is the public request only.
        assertNotEquals(a,b);String value=a.substring(JoinPhrase.PREFIX.length()+2,a.lastIndexOf('.'));
        assertEquals(32,Protocol.un64(value).length);assertEquals(JoinPhrase.PREFIX+"R."+value+"."+request,a);
    }
    @Test public void malformedOldAndWeakInputsAreRefused()throws Exception{
        String request=fileRequest(friend,"Sam");String[] made=JoinPhrase.request(PHRASE,request,TestDevice.E);
        assertThrows(SecurityException.class,()->JoinPhrase.requestInside("QKJ4:abc"));
        SecurityException old=assertThrows(SecurityException.class,()->JoinPhrase.requestInside("EJP1:abc."+request));assertTrue(old.getMessage().contains("older Enigma"));
        assertTrue(JoinPhrase.joiningFile("EJP1:abc."+request));assertTrue(JoinPhrase.joiningFile(made[0]));assertFalse(JoinPhrase.joiningFile("ENG6:abc"));
        assertThrows(SecurityException.class,()->JoinPhrase.requestInside(JoinPhrase.PREFIX+"R.."+request));
        assertThrows(SecurityException.class,()->JoinPhrase.open(made[1],request,made[0]));
        assertThrows(SecurityException.class,()->JoinPhrase.invitation(PHRASE,JoinPhrase.PREFIX+"R.AAAA."+request,"QKG4:AAAA",TestDevice.E));
        assertThrows(IllegalArgumentException.class,()->JoinPhrase.requireStrong("tiger nine"));
        assertThrows(IllegalArgumentException.class,()->JoinPhrase.requireStrong("a b c d"));
        assertThrows(IllegalArgumentException.class,()->JoinPhrase.request("tiger nine",request,TestDevice.E));
        JoinPhrase.requireStrong(PHRASE);
    }
    @Test public void aPassphraseAdmitsOneRequest()throws Exception{
        Map<String,String> phrases=new LinkedHashMap<>();
        assertNotNull(JoinPhrase.claim(phrases,PHRASE,"request-1"));
        assertNull(JoinPhrase.claim(phrases,"orange tiger harbour nine","request-1"));
        assertThrows(SecurityException.class,()->JoinPhrase.claim(phrases,"ORANGE tiger harbour nine","request-2"));
        assertNotNull(JoinPhrase.claim(phrases,"purple tiger harbour nine","request-2"));assertEquals(2,phrases.size());
        for(String tag:phrases.keySet())assertFalse(tag.contains("tiger"));
    }
    @Test public void fileRequestLifetimesAreFixedChoicesAndWorkOnce()throws Exception{
        for(long window:JoinProtocol.FILE_WINDOWS){JoinProtocol.Request r=JoinProtocol.parseRequest(JoinProtocol.request(friend.id,friend.pools,TestDevice.E,"Sam",window));assertEquals(window,r.expires-r.created);}
        assertEquals(4,JoinProtocol.FILE_WINDOWS.length);assertEquals(JoinProtocol.FILE_WINDOW,JoinProtocol.FILE_WINDOWS[2]);assertEquals(Expiry.MAX_TTL,JoinProtocol.FILE_WINDOWS[3]);
        assertThrows(IllegalArgumentException.class,()->JoinProtocol.request(friend.id,friend.pools,TestDevice.E,"Sam",JoinProtocol.FILE_WINDOW+1));
        assertThrows(IllegalArgumentException.class,()->JoinProtocol.request(friend.id,friend.pools,TestDevice.E,"Sam",2L*JoinProtocol.FILE_WINDOWS[3]));
        String request=fileRequest(friend,"Sam");
        JoiningFlow.invite(group,request,owner.id,owner.pools,TestDevice.E,used,pending,cache);
        Protocol.Group other=JoinProtocol.create("Other","Chris",owner.id,owner.pools,TestDevice.E);
        assertThrows(SecurityException.class,()->JoiningFlow.invite(other,request,owner.id,owner.pools,TestDevice.E,used,pending,cache));
    }
    @Test public void thirtyDayRequestJoins()throws Exception{
        String request=JoinProtocol.request(friend.id,friend.pools,TestDevice.E,"Sam",JoinProtocol.FILE_WINDOWS[3]);String[] made=JoinPhrase.request(PHRASE,request,TestDevice.E);
        Protocol.Group joined=JoinProtocol.accept(JoinPhrase.open(made[1],request,invite(made[0],PHRASE)),request,friend.id,friend.pools);
        assertEquals(group.id,joined.id);
    }
}
