package app.quietkey;

import static org.junit.Assert.*;

import android.content.Context;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * 2.1.0 (stage R2) end to end on a device, against a real relay program. Opt-in and emulator-only:
 * -e enigmaRelay "enigma-relay:1?host=10.0.2.2&port=…&pin=…&code=…" on a fresh, disposable
 * installation. The test seeds Alex's phone with a group shared with "Sam", then plays Sam with
 * Sam's own keys through the relay: Alex's phone must announce itself, receive Sam's message by
 * itself (tagged "via relay"), reply by relay automatically, and show ✓✓ once Sam's receipt arrives.
 * 2.2.0: a second test sets a primary relay that is down and the real relay as the backup: the reply
 * must go through the backup, and with both down the phone must say so and offer another way.
 */
@RunWith(AndroidJUnit4.class)
public final class RelayFlowTest {
    private static final String PASS="Relay test passphrase",PIN="2580";
    private static final Entropy ENTROPY=new Entropy();
    Identity sam;KeyPools samPools=new KeyPools();String samFp,alexFp;Protocol.Group family;RelayLink link,primaryDown;boolean backup;

    @Test public void messagesTravelThroughTheRelayBothWays()throws Exception{
        String arg=InstrumentationRegistry.getArguments().getString("enigmaRelay");
        Assume.assumeTrue(arg!=null&&!arg.isEmpty());
        Assume.assumeTrue(Build.FINGERPRINT.contains("generic")||Build.MODEL.contains("sdk_gphone"));
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse("Needs a fresh installation",new PasswordLock(context).configured());
        link=RelayLink.parse(arg);seed(context);
        try(ActivityScenario<MainActivity> s=ActivityScenario.launch(MainActivity.class)){
            waitFor(s,"Unlock Enigma");setEditor(s,null,PASS);click(s,"Unlock");waitFor(s,"Enter your PIN");setEditor(s,null,PIN);click(s,"Unlock");waitFor(s,"GROUP CHATS");
            waitRelay(s,0,"connected");

            // 1. Alex's phone tells the group it is on this relay.
            List<SealedProtocol.Opened> got=collect(1);
            RelayControl note=RelayControl.parse(got.get(0).body);assertTrue(RelayControl.is(got.get(0).name,got.get(0).mime));
            assertEquals(RelayControl.RELAY,note.type);assertEquals(link.pinText(),note.pin);assertEquals(alexFp,got.get(0).sender);

            // 2. Sam says the same, then writes to the group chat by relay.
            put(sealFromSam(RelayControl.NAME,RelayControl.MIME,RelayControl.onRelay(link.pinText()),false));
            byte[] hello=sealFromSam(Inbox.TEXT_NAME,Inbox.TEXT_MIME,"Hi from Sam, by relay".getBytes(StandardCharsets.UTF_8),true);String helloId=SealedProtocol.idOf(hello);put(hello);
            waitFor(s,"Sam: Hi from Sam, by relay");shot(s,"r1-chats");
            // Alex's phone already knew Sam was on the relay, so no reply note is expected; it does send a receipt.
            List<SealedProtocol.Opened> receipts=collect(1);RelayControl r=RelayControl.parse(receipts.get(0).body);
            assertEquals(RelayControl.GOT,r.type);assertEquals(Collections.singletonList(helloId),r.ids);

            // 3. In the chat: tagged via relay, and replies go by relay automatically.
            clickRow(s,"Family");waitContains(s,"via relay");waitFor(s,"Send by: Relay (all on relay) ▾");
            setEditor(s,"Message to Family","Got it, replying by relay");clickDescription(s,"Send");
            waitContains(s,"✓ relay");

            // 4. Sam receives it and sends a receipt; Alex's phone shows it delivered.
            List<SealedProtocol.Opened> reply=collect(1);
            assertEquals("Got it, replying by relay",new String(reply.get(0).body,StandardCharsets.UTF_8));assertEquals(alexFp,reply.get(0).sender);assertTrue(reply.get(0).everyone);
            put(sealFromSam(RelayControl.NAME,RelayControl.MIME,RelayControl.got(Collections.singletonList(reply.get(0).messageId)),false));
            waitContains(s,"✓✓ delivered");shot(s,"r2-chat");
            clickRow(s,"Send by: Relay (all on relay) ▾");Thread.sleep(1200);shot(s,"r3-send-by");dismiss(s);
            clickDescription(s,"Back to chats");waitFor(s,"GROUP CHATS");click(s,"Device");waitContains(s,"· connected");clickRow(s,"Relay server: 10.0.2.2:"+link.port+" · connected");waitFor(s,"Connected: collecting your messages");shot(s,"r4-relay");
            // 2.3.0: share the relay from this screen; the QR shown is this relay's join link.
            click(s,"Share this relay (QR)");await(s,"Share this relay",a->dialogShows(a,"Anyone who scans this can use the relay"));shot(s,"r5-share");
            AtomicReference<String> scanned=new AtomicReference<>();
            s.onActivity(a->{try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("transientDialog");f.setAccessible(true);android.app.Dialog d=(android.app.Dialog)f.get(a);
                android.widget.ImageView img=(android.widget.ImageView)byDescription(d.getWindow().getDecorView(),"Relay join QR");assertNotNull(img);android.graphics.Bitmap bm=((android.graphics.drawable.BitmapDrawable)img.getDrawable()).getBitmap();
                int w=bm.getWidth(),h=bm.getHeight();int[] px=new int[w*h];bm.getPixels(px,0,w,0,0,w,h);
                scanned.set(new com.google.zxing.qrcode.QRCodeReader().decode(new com.google.zxing.BinaryBitmap(new com.google.zxing.common.HybridBinarizer(new com.google.zxing.RGBLuminanceSource(w,h,px)))).getText());}catch(Exception e){throw new AssertionError(e);}});
            assertEquals("the shared QR is this relay's join link",link.toLink(),scanned.get());dismiss(s);
        }
    }

    @Test public void aMessageFailsOverToTheBackupRelay()throws Exception{
        String arg=InstrumentationRegistry.getArguments().getString("enigmaRelay");
        Assume.assumeTrue(arg!=null&&!arg.isEmpty());
        Assume.assumeTrue(Build.FINGERPRINT.contains("generic")||Build.MODEL.contains("sdk_gphone"));
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        Assume.assumeFalse("Runs on a fresh installation; the first test used it",new PasswordLock(context).configured());
        link=RelayLink.parse(arg);
        // Nothing listens on port 9 of the PC: a primary relay that is down (its own, different key).
        RelayLink down=new RelayLink(link.host,9,Protocol.random(32),Protocol.random(16)),down2=new RelayLink(link.host,9,Protocol.random(32),Protocol.random(16));
        backup=true;primaryDown=down;seed(context);
        try(ActivityScenario<MainActivity> s=ActivityScenario.launch(MainActivity.class)){
            waitFor(s,"Unlock Enigma");setEditor(s,null,PASS);click(s,"Unlock");waitFor(s,"Enter your PIN");setEditor(s,null,PIN);click(s,"Unlock");waitFor(s,"GROUP CHATS");
            waitRelay(s,1,"connected");
            RelayControl note=RelayControl.parse(collect(1).get(0).body);assertEquals("announced on the backup",link.pinText(),note.pin);
            // Sam is on both relays (says so for each, through the one that works).
            put(sealFromSam(RelayControl.NAME,RelayControl.MIME,RelayControl.onRelay(down.pinText()),false));
            put(sealFromSam(RelayControl.NAME,RelayControl.MIME,RelayControl.onRelay(link.pinText()),false));
            await(s,"Sam on both relays",a->{String pins=vault(a).relayPeers.get(samFp);return RelayChoice.on(pins,down.pinText())&&RelayChoice.on(pins,link.pinText());});
            clickRow(s,"Family");waitFor(s,"Send by: Relay (all on relay) ▾");
            setEditor(s,"Message to Family","Primary is down, this goes by the backup");clickDescription(s,"Send");
            waitContains(s,"✓ relay");
            List<SealedProtocol.Opened> got=collect(1);assertEquals("Primary is down, this goes by the backup",new String(got.get(0).body,StandardCharsets.UTF_8));
            // Both down: the phone says so, keeps the message marked not sent and offers another way.
            s.onActivity(a->vault(a).relay2=down2.toLink());
            setEditor(s,"Message to Family","Nothing gets through");clickDescription(s,"Send");
            await(s,"Both relays are down",a->dialogShows(a,"Both relays are down"));
            await(s,"another way offered",a->dialogShows(a,"Send another way")||dialogShows(a,"Send by Signal"));
            shot(s,"f1-both-down");dismiss(s);waitContains(s,"relay · not sent, tap to retry");shot(s,"f2-not-sent");
            s.onActivity(a->vault(a).relay2=link.toLink());
            clickDescription(s,"Back to chats");waitFor(s,"GROUP CHATS");click(s,"Device");waitContains(s,"+ backup");clickRow(s,"Relay server: 10.0.2.2:9 + backup");waitFor(s,"BACKUP RELAY");Thread.sleep(1500);shot(s,"f3-relay-page");
        }
    }
    private static Vault vault(MainActivity a){try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("vault");f.setAccessible(true);return (Vault)f.get(a);}catch(Exception e){throw new AssertionError(e);}}
    private static boolean dialogShows(MainActivity a,String text){
        try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("transientDialog");f.setAccessible(true);android.app.Dialog d=(android.app.Dialog)f.get(a);
            return d!=null&&d.isShowing()&&find(d.getWindow().getDecorView(),text,true)!=null;}catch(Exception e){throw new AssertionError(e);}
    }
    private static void waitRelay(ActivityScenario<MainActivity> s,int slot,String value)throws Exception{
        AtomicReference<String> last=new AtomicReference<>();
        try{await(s,"relay "+slot+" "+value,a->{try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("relayStatus");f.setAccessible(true);last.set(String.valueOf(((java.util.concurrent.atomic.AtomicReferenceArray<?>)f.get(a)).get(slot)));return value.equals(last.get());}catch(Exception e){throw new AssertionError(e);}});}
        catch(AssertionError e){throw new AssertionError("relay "+slot+" was \""+last.get()+"\"",e);}
    }

    // ---- Sam, outside the app ----
    private byte[] sealFromSam(String name,String mime,byte[] body,boolean everyone)throws Exception{
        Identity.Public alex=SealedProtocol.member(family,alexFp);long now=System.currentTimeMillis();
        List<SealedProtocol.Recipient> to=Collections.singletonList(new SealedProtocol.Recipient(alex,samPools.theirBackup(alexFp),samPools.take(alexFp),samPools.issue(sam,ENTROPY,alexFp,KeyPools.REFILL,now)));
        return SealedProtocol.seal(family,sam,samPools.backup(sam,ENTROPY,now),to,new SealedProtocol.Content(name,mime,body,0,false,everyone,null),new byte[0],ENTROPY);
    }
    private void put(byte[] packet)throws Exception{
        try(RelayLink.Session s=link.send(15000)){s.put(Base64.getUrlDecoder().decode(SealedProtocol.idOf(packet)),Collections.singletonList(link.mailboxOf(SealedProtocol.member(family,alexFp).sign)),RelayLink.pad(packet));}
    }
    /** Collects exactly {@code n} packages from Sam's mailbox (waiting up to a minute), opening each with Sam's keys. */
    private List<SealedProtocol.Opened> collect(int n)throws Exception{
        List<SealedProtocol.Opened> out=new ArrayList<>();long until=System.currentTimeMillis()+60000;
        try(RelayLink.Session s=link.mailbox(sam,15000)){
            while(out.size()<n&&System.currentTimeMillis()<until)for(RelayLink.Item item:s.await(10)){
                SealedProtocol.Opened o=SealedProtocol.open(family,sam,samPools,RelayLink.unpad(s.get(item.id)));SealedProtocol.accept(family,samPools,o);out.add(o);s.done(item.id);
            }
        }
        assertEquals(n,out.size());return out;
    }

    // ---- seed ----
    private void seed(Context context)throws Exception{
        ENTROPY.addCamera(MessageDigest.getInstance("SHA-256").digest("relay flow".getBytes(StandardCharsets.UTF_8)));
        byte[] key=new PasswordLock(context).create(PASS.toCharArray()),master=Protocol.random(32);Vault v;try{new PinLock(context).set(key,PIN,"0000",master);v=new Vault(context,master);}finally{Arrays.fill(key,(byte)0);Arrays.fill(master,(byte)0);}
        v.deviceName="Alex's phone";v.setupCompleted=true;v.setupCapturedAt=System.currentTimeMillis();v.identity=Identity.generate(ENTROPY);alexFp=v.identity.fingerprint();
        sam=Identity.generate(ENTROPY);samFp=sam.fingerprint();
        family=JoinProtocol.create("Family",v.deviceName,v.identity,v.pools,ENTROPY);v.groups.add(family);v.personalGroupId=family.id;
        long now=System.currentTimeMillis();
        v.pools.setTheirBackup(samFp,sam.publicKey,samPools.backup(sam,ENTROPY,now));v.pools.addTheirs(samFp,sam.publicKey,samPools.issue(sam,ENTROPY,alexFp,KeyPools.POOL,now));
        samPools.setTheirBackup(alexFp,v.identity.publicKey,v.pools.backup(v.identity,ENTROPY,now));samPools.addTheirs(alexFp,v.identity.publicKey,v.pools.issue(v.identity,ENTROPY,samFp,KeyPools.POOL,now));
        family.members.put(samFp,Protocol.b64(sam.publicKey.encode()));family.memberNames.put(samFp,"Sam");family.memberStatus.put(samFp,"Joined");JoinProtocol.signRoster(family,v.identity,v.pools,ENTROPY,Collections.emptyMap());
        if(backup){v.relay=primaryDown.toLink();v.relay2=link.toLink();}else v.relay=link.toLink();v.save();
        // Sam's copy of the group: same ID, secret and members (what joining would have given Sam).
        Protocol.Group copy=new Protocol.Group(family.id,family.name,family.seed.clone(),family.expires,family.owner);copy.members.putAll(family.members);copy.memberNames.putAll(family.memberNames);copy.rosterRevision=family.rosterRevision;copy.roster=family.roster;
        v.close();family=copy;
    }

    // ---- screenshots (opt-in: -e enigmaRelayShots true; for showing the owner, not for docs/screenshots) ----
    private static void shot(ActivityScenario<MainActivity> s,String name)throws Exception{
        if(!"true".equals(InstrumentationRegistry.getArguments().getString("enigmaRelayShots")))return;
        Thread.sleep(500);
        s.onActivity(a->{
            View root=a.getWindow().getDecorView();android.graphics.Bitmap full=render(root);
            try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("transientDialog");f.setAccessible(true);android.app.Dialog d=(android.app.Dialog)f.get(a);
                if(d!=null&&d.isShowing()){android.graphics.Bitmap dialog=render(d.getWindow().getDecorView());android.graphics.Canvas c=new android.graphics.Canvas(full);c.drawColor(0x99000000);c.drawBitmap(dialog,(full.getWidth()-dialog.getWidth())/2f,(full.getHeight()-dialog.getHeight())/2f,null);dialog.recycle();}
                java.io.File dir=new java.io.File(a.getExternalFilesDir(null),"relayshots");assertTrue(dir.isDirectory()||dir.mkdirs());
                try(java.io.FileOutputStream out=new java.io.FileOutputStream(new java.io.File(dir,name+".png"))){full.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);}full.recycle();
            }catch(Exception e){throw new AssertionError(e);}
        });
    }
    private static android.graphics.Bitmap render(View v){android.graphics.Bitmap b=android.graphics.Bitmap.createBitmap(v.getWidth(),v.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);v.draw(new android.graphics.Canvas(b));return b;}
    private static void dismiss(ActivityScenario<MainActivity> s)throws Exception{s.onActivity(a->{try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("transientDialog");f.setAccessible(true);android.app.Dialog d=(android.app.Dialog)f.get(a);if(d!=null)d.dismiss();}catch(Exception e){throw new AssertionError(e);}});Thread.sleep(300);}

    // ---- UI helpers ----
    private static TextView find(View view,String text,boolean contains){
        if(view instanceof TextView){String t=((TextView)view).getText().toString();if(contains?t.contains(text):t.equals(text))return (TextView)view;}
        if(view instanceof ViewGroup){ViewGroup g=(ViewGroup)view;for(int i=0;i<g.getChildCount();i++){TextView f=find(g.getChildAt(i),text,contains);if(f!=null)return f;}}return null;
    }
    private static View byDescription(View view,String d){
        if(d.contentEquals(view.getContentDescription()==null?"":view.getContentDescription()))return view;
        if(view instanceof ViewGroup){ViewGroup g=(ViewGroup)view;for(int i=0;i<g.getChildCount();i++){View f=byDescription(g.getChildAt(i),d);if(f!=null)return f;}}return null;
    }
    private static EditText editor(View view){if(view instanceof EditText)return (EditText)view;if(view instanceof ViewGroup){ViewGroup g=(ViewGroup)view;for(int i=0;i<g.getChildCount();i++){EditText e=editor(g.getChildAt(i));if(e!=null)return e;}}return null;}
    private static void await(ActivityScenario<MainActivity> s,String what,java.util.function.Predicate<MainActivity> ok)throws Exception{
        long until=System.currentTimeMillis()+60000;
        while(System.currentTimeMillis()<until){AtomicBoolean b=new AtomicBoolean();s.onActivity(a->b.set(ok.test(a)));if(b.get())return;Thread.sleep(250);}
        fail("Screen did not show "+what);
    }
    private static void waitFor(ActivityScenario<MainActivity> s,String text)throws Exception{await(s,text,a->find(a.getWindow().getDecorView(),text,false)!=null);}
    private static void waitContains(ActivityScenario<MainActivity> s,String text)throws Exception{await(s,text,a->find(a.getWindow().getDecorView(),text,true)!=null);}
    private static void waitField(ActivityScenario<MainActivity> s,String field,String value)throws Exception{
        AtomicReference<String> last=new AtomicReference<>();
        try{await(s,field+"="+value,a->{try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField(field);f.setAccessible(true);last.set(String.valueOf(f.get(a)));return value.equals(last.get());}catch(Exception e){throw new AssertionError(e);}});}
        catch(AssertionError e){throw new AssertionError(field+" was \""+last.get()+"\"",e);}
    }
    private static void click(ActivityScenario<MainActivity> s,String text){s.onActivity(a->{TextView v=find(a.getWindow().getDecorView(),text,false);assertNotNull(text,v);assertTrue(v.performClick());});}
    private static void clickRow(ActivityScenario<MainActivity> s,String text){s.onActivity(a->{View v=find(a.getWindow().getDecorView(),text,false);assertNotNull(text,v);while(v!=null&&!v.isClickable())v=v.getParent() instanceof View?(View)v.getParent():null;assertNotNull(text,v);assertTrue(v.performClick());});}
    private static void clickDescription(ActivityScenario<MainActivity> s,String d){s.onActivity(a->{View v=byDescription(a.getWindow().getDecorView(),d);assertNotNull(d,v);assertTrue(v.performClick());});}
    private static void setEditor(ActivityScenario<MainActivity> s,String description,String text){
        s.onActivity(a->{View root=a.getWindow().getDecorView();EditText e=description==null?editor(root):(EditText)byDescription(root,description);assertNotNull(description,e);e.setText(text);});
    }
}
