package app.quietkey;

import android.content.Context;
import android.graphics.*;
import android.os.Build;
import android.view.*;
import android.widget.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

/**
 * README screenshots. Opt-in and emulator-only (-e enigmaScreenshots true): seeds a fresh,
 * disposable installation with demo members and genuinely encrypted demo messages, then renders
 * real screens to PNG inside the app (FLAG_SECURE blocks ordinary screen capture).
 * Output: /sdcard/Android/data/<package>/files/screenshots/.
 */
@RunWith(AndroidJUnit4.class)
public final class ScreenshotTest {
    private static final String PASS="Screenshot demo passphrase",PIN="2580";
    private static final long MIN=60000;

    @Test public void readmeScreens()throws Exception{
        Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("enigmaScreenshots")));
        Assume.assumeTrue(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"));
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse("Needs a fresh installation",new PasswordLock(context).configured());
        seed(context);
        try(ActivityScenario<MainActivity> s=ActivityScenario.launch(MainActivity.class)){
            waitFor(s,"Unlock Enigma");shot(s,"01-unlock");
            s.onActivity(a->editor(a.getWindow().getDecorView()).setText(PASS));click(s,"Unlock");waitFor(s,"Enter your PIN");shot(s,"10-pin");
            s.onActivity(a->editor(a.getWindow().getDecorView()).setText(PIN));click(s,"Unlock");waitFor(s,"GROUP CHATS");shot(s,"02-messages");
            clickRow(s,"Family");waitFor(s,"To everyone (2): Sam, Jordan");shot(s,"03-chat");
            s.onActivity(a->assertTrue(findDescription(a.getWindow().getDecorView(),"Send").performLongClick()));waitFor(s,"Use for this chat from now on");shot(s,"06-send");
            dismiss(s);back(s);waitFor(s,"GROUP CHATS");
            clickRow(s,"Sam");waitFor(s,"Direct \u00b7 only Sam \u00b7 Family");Thread.sleep(1500);shot(s,"05-message");
            s.onActivity(a->assertTrue(((View)findDescription(a.getWindow().getDecorView(),"Photo beach.jpg").getParent()).performClick()));waitFor(s,"Back to chat");shot(s,"04-photo");
            back(s);waitFor(s,"Direct \u00b7 only Sam \u00b7 Family");
            // 2.4.0 photo: the camera button is there; a photo the camera app saved is attached like a file.
            s.onActivity(a->assertNotNull("camera button",findDescription(a.getWindow().getDecorView(),"Take a photo")));
            s.onActivity(a->{try{java.io.File dir=new java.io.File(a.getCacheDir(),"camera");assertTrue(dir.isDirectory()||dir.mkdirs());java.io.File f=new java.io.File(dir,"Photo-test.jpg");
                android.graphics.Bitmap bm=android.graphics.Bitmap.createBitmap(64,48,android.graphics.Bitmap.Config.ARGB_8888);bm.eraseColor(0xff336699);try(java.io.FileOutputStream o=new java.io.FileOutputStream(f)){bm.compress(android.graphics.Bitmap.CompressFormat.JPEG,90,o);}
                java.lang.reflect.Field c=MainActivity.class.getDeclaredField("cameraFile");c.setAccessible(true);c.set(a,f);java.lang.reflect.Method m=MainActivity.class.getDeclaredMethod("tookPhoto",boolean.class);m.setAccessible(true);m.invoke(a,true);}catch(Exception e){throw new AssertionError(e);}});
            waitFor(s,"\ud83d\udcce Photo-test.jpg");click(s,"Remove");
            s.onActivity(a->{java.io.File[] left=new java.io.File(a.getCacheDir(),"camera").listFiles();assertTrue("plain photo deleted on Remove",left==null||left.length==0);});
            back(s);waitFor(s,"GROUP CHATS");
            // 2.4.0 New chat: one list, groups then people with ticks, one button.
            click(s,"New chat");waitFor(s,"PEOPLE");clickRow(s,"Sam");waitStarts(s,"Chat with Sam");clickRow(s,"Jordan");waitStarts(s,"Chat with Sam, Jordan");shot(s,"12-new-chat");
            s.onActivity(a->assertTrue(findDescription(a.getWindow().getDecorView(),"Start chat").performClick()));{long until=System.currentTimeMillis()+30000;boolean ok=false;while(!ok&&System.currentTimeMillis()<until){java.util.concurrent.atomic.AtomicBoolean f=new java.util.concurrent.atomic.AtomicBoolean();s.onActivity(a->f.set(find(a.getWindow().getDecorView(),"Only Sam, Jordan \u00b7 Family")!=null||find(a.getWindow().getDecorView(),"Only Jordan, Sam \u00b7 Family")!=null));ok=f.get();if(!ok)Thread.sleep(200);}assertTrue("small chat with Sam and Jordan opened",ok);}
            back(s);click(s,"Open received");waitFor(s,"Open .enigma file");shot(s,"07-receive");
            click(s,"Device");click(s,"Security & unlock");waitFor(s,"Lock Enigma now");shot(s,"11-security");
            click(s,"Device");click(s,"Relay server: not set");waitFor(s,"Scan the relay's QR code");shot(s,"13-relay");
            click(s,"Groups");waitFor(s,"Create a group");shot(s,"08-groups");
            click(s,"Join group");Thread.sleep(500);shot(s,"09-join");
        }
    }

    private static final Entropy ENTROPY=new Entropy();
    private static final class Demo {
        final Identity id=Identity.generate(ENTROPY);final KeyPools pools=new KeyPools();final String fp=id.fingerprint();
    }
    private void seed(Context context)throws Exception{
        ENTROPY.addCamera(MessageDigest.getInstance("SHA-256").digest("screenshot demo".getBytes(StandardCharsets.UTF_8)));
        byte[] key=new PasswordLock(context).create(PASS.toCharArray()),master=Protocol.random(32);Vault v;try{new PinLock(context).set(key,PIN,"0000",master);v=new Vault(context,master);}finally{Arrays.fill(key,(byte)0);Arrays.fill(master,(byte)0);}
        v.deviceName="Alex's phone";v.setupCompleted=true;v.setupCapturedAt=System.currentTimeMillis();v.identity=Identity.generate(ENTROPY);
        Demo sam=new Demo(),jordan=new Demo();
        Protocol.Group family=JoinProtocol.create("Family",v.deviceName,v.identity,v.pools,ENTROPY),work=JoinProtocol.create("Work",v.deviceName,v.identity,v.pools,ENTROPY);
        v.groups.add(family);v.groups.add(work);v.personalGroupId=family.id;
        member(v,family,sam,"Sam");member(v,family,jordan,"Jordan");member(v,work,jordan,"Jordan");
        link(sam,jordan);long now=System.currentTimeMillis();String M=String.valueOf(SealedProtocol.MENTION);
        // Family group chat: to everyone, with @mentions.
        file(context,v,family,sam,Arrays.asList(jordan),true,null,Inbox.TEXT_NAME,Inbox.TEXT_MIME,"Dinner at ours Saturday? 6pm".getBytes(StandardCharsets.UTF_8),now-130*MIN,MessageRecord.ROUTE_FILE);
        file(context,v,family,null,Arrays.asList(sam,jordan),true,null,Inbox.TEXT_NAME,Inbox.TEXT_MIME,"I'm in. Bringing dessert".getBytes(StandardCharsets.UTF_8),now-125*MIN,MessageRecord.ROUTE_SIGNAL);
        file(context,v,family,jordan,Arrays.asList(sam),true,Arrays.asList("me"),Inbox.TEXT_NAME,Inbox.TEXT_MIME,(M+" can you bring the folding chairs?").getBytes(StandardCharsets.UTF_8),now-40*MIN,MessageRecord.ROUTE_FILE);
        file(context,v,family,null,Arrays.asList(sam,jordan),true,Arrays.asList(jordan.fp),Inbox.TEXT_NAME,Inbox.TEXT_MIME,(M+" yes, two of them").getBytes(StandardCharsets.UTF_8),now-35*MIN,MessageRecord.ROUTE_SIGNAL);
        // Direct chat with Sam: only the two of you.
        file(context,v,family,sam,null,false,null,Inbox.TEXT_NAME,Inbox.TEXT_MIME,"Gate code for Saturday is 4471. See you at 6!".getBytes(StandardCharsets.UTF_8),now-95*MIN,MessageRecord.ROUTE_FILE);
        file(context,v,family,null,Arrays.asList(sam),false,null,Inbox.TEXT_NAME,Inbox.TEXT_MIME,"Perfect, thanks. Sending the signed lease now.".getBytes(StandardCharsets.UTF_8),now-90*MIN,MessageRecord.ROUTE_SIGNAL);
        file(context,v,family,null,Arrays.asList(sam),false,null,"Lease 2026 signed.pdf","application/pdf","%PDF-1.4 demo".getBytes(StandardCharsets.US_ASCII),now-89*MIN,MessageRecord.ROUTE_EMAIL);
        file(context,v,family,sam,null,false,null,"beach.jpg","image/jpeg",photo(),now-12*MIN,MessageRecord.ROUTE_FILE);
        // A small chat with Sam and Jordan, and a Work direct chat.
        file(context,v,family,null,Arrays.asList(sam,jordan),false,null,Inbox.TEXT_NAME,Inbox.TEXT_MIME,"Surprise party for Mum: keep it quiet".getBytes(StandardCharsets.UTF_8),now-26*60*MIN,MessageRecord.ROUTE_TEXT);
        file(context,v,work,jordan,null,false,null,"Q3 board pack.pdf","application/pdf","%PDF-1.4 demo".getBytes(StandardCharsets.US_ASCII),now-180*MIN,MessageRecord.ROUTE_FILE);
        v.save();v.close();
    }
    /** What joining leaves behind: both sides hold the other's backup key and a pool of one-time keys. */
    private static void member(Vault v,Protocol.Group g,Demo m,String name)throws Exception{
        long now=System.currentTimeMillis();
        v.pools.setTheirBackup(m.fp,m.id.publicKey,m.pools.backup(m.id,ENTROPY,now));v.pools.addTheirs(m.fp,m.id.publicKey,m.pools.issue(m.id,ENTROPY,v.identity.fingerprint(),KeyPools.POOL,now));
        m.pools.setTheirBackup(v.identity.fingerprint(),v.identity.publicKey,v.pools.backup(v.identity,ENTROPY,now));m.pools.addTheirs(v.identity.fingerprint(),v.identity.publicKey,v.pools.issue(v.identity,ENTROPY,m.fp,KeyPools.POOL,now));
        g.members.put(m.fp,Protocol.b64(m.id.publicKey.encode()));g.memberNames.put(m.fp,name);g.memberStatus.put(m.fp,"Joined");JoinProtocol.signRoster(g,v.identity,v.pools,ENTROPY,Collections.emptyMap());
    }
    private static void link(Demo x,Demo y){
        long now=System.currentTimeMillis();
        x.pools.setTheirBackup(y.fp,y.id.publicKey,y.pools.backup(y.id,ENTROPY,now));x.pools.addTheirs(y.fp,y.id.publicKey,y.pools.issue(y.id,ENTROPY,x.fp,KeyPools.POOL,now));
        y.pools.setTheirBackup(x.fp,x.id.publicKey,x.pools.backup(x.id,ENTROPY,now));y.pools.addTheirs(x.fp,x.id.publicKey,x.pools.issue(x.id,ENTROPY,y.fp,KeyPools.POOL,now));
    }
    /**
     * A real ENG6 package, opened and stored as the app does. sender null = this device, sending to
     * {@code people}; otherwise the demo member sends to this device plus {@code people}. In
     * mentions, "me" stands for this device.
     */
    private static void file(Context context,Vault v,Protocol.Group g,Demo sender,List<Demo> people,boolean everyone,List<String> mentions,String name,String mime,byte[] body,long created,String route)throws Exception{
        boolean outgoing=sender==null;String me=v.identity.fingerprint();Identity from=outgoing?v.identity:sender.id;KeyPools fromPools=outgoing?v.pools:sender.pools;
        List<Identity.Public> to=new ArrayList<>();if(!outgoing)to.add(v.identity.publicKey);if(people!=null)for(Demo d:people)to.add(d.id.publicKey);
        List<SealedProtocol.Recipient> list=new ArrayList<>();List<String> ids=new ArrayList<>();for(Identity.Public p:to){String id=p.fingerprint();ids.add(id);list.add(new SealedProtocol.Recipient(p,fromPools.theirBackup(id),fromPools.take(id),null));}
        List<String> mentioned=new ArrayList<>();if(mentions!=null)for(String m:mentions)mentioned.add(m.equals("me")?me:m);
        byte[] packet=SealedProtocol.seal(g,from,fromPools.backup(from,ENTROPY,created),list,new SealedProtocol.Content(name,mime,body,0,false,everyone,mentioned),new byte[0],ENTROPY);
        String id=SealedProtocol.idOf(packet),plain=UUID.randomUUID()+".plain",packetName="";
        if(outgoing){File packages=new File(context.getFilesDir(),"packages");assertTrue(packages.isDirectory()||packages.mkdirs());packetName=id+".enigma";Files.write(new File(packages,packetName).toPath(),packet);}
        else{SealedProtocol.Opened o=SealedProtocol.open(g,v.identity,v.pools,packet);SealedProtocol.accept(g,v.pools,o);assertArrayEquals(body,o.body);assertEquals(everyone,o.everyone);assertEquals(mentioned,o.mentions);g.seen.add(o.messageId);}
        File history=new File(context.getFilesDir(),"history");assertTrue(history.isDirectory()||history.mkdirs());byte[] key=v.historyKey(plain),nonce=Protocol.random(12);
        ByteArrayOutputStream stored=new ByteArrayOutputStream();stored.write(nonce);stored.write(Protocol.aes(javax.crypto.Cipher.ENCRYPT_MODE,key,nonce,plain.getBytes(StandardCharsets.UTF_8),body));Files.write(new File(history,plain).toPath(),stored.toByteArray());
        v.history.add(new MessageRecord(id,g.id,from.fingerprint(),ids,"file",plain,name,mime,packetName,created,0,outgoing,false,everyone,mentioned,route));
    }
    /** A drawn stand-in for a holiday photo. */
    private static byte[] photo(){
        Bitmap b=Bitmap.createBitmap(1200,900,Bitmap.Config.ARGB_8888);Canvas c=new Canvas(b);Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0,0,0,560,0xff2b6cb0,0xfff6ad55,Shader.TileMode.CLAMP));c.drawRect(0,0,1200,560,p);p.setShader(null);
        p.setColor(0xffffe08a);c.drawCircle(860,430,110,p);
        p.setShader(new LinearGradient(0,560,0,700,0xff2c7a7b,0xff81e6d9,Shader.TileMode.CLAMP));c.drawRect(0,540,1200,700,p);p.setShader(null);
        p.setColor(0xfff6e0b5);Path sand=new Path();sand.moveTo(0,700);sand.quadTo(600,620,1200,690);sand.lineTo(1200,900);sand.lineTo(0,900);sand.close();c.drawPath(sand,p);
        p.setColor(0xff5a3e2b);c.drawRect(200,520,222,760,p);p.setColor(0xff2f855a);for(int i=0;i<5;i++){Path leaf=new Path();leaf.moveTo(211,520);leaf.quadTo(211+(i-2)*90,430,211+(i-2)*150,540);leaf.quadTo(211+(i-2)*80,470,211,520);c.drawPath(leaf,p);}
        ByteArrayOutputStream out=new ByteArrayOutputStream();b.compress(Bitmap.CompressFormat.JPEG,88,out);b.recycle();return out.toByteArray();
    }

    // ---- rendering and UI helpers ----
    private void shot(ActivityScenario<MainActivity> s,String name)throws Exception{
        Thread.sleep(400);
        s.onActivity(a->{
            View view=a.getWindow().getDecorView();
            try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("transientDialog");f.setAccessible(true);android.app.Dialog d=(android.app.Dialog)f.get(a);
                if(d!=null&&d.isShowing()){View back=view;Bitmap full=render(back);View dv=d.getWindow().getDecorView();Bitmap dialog=render(dv);
                    Canvas c=new Canvas(full);c.drawColor(0x99000000);c.drawBitmap(dialog,(full.getWidth()-dialog.getWidth())/2f,(full.getHeight()-dialog.getHeight())/2f,null);dialog.recycle();save(a,name,full);return;}
            }catch(Exception e){throw new AssertionError(e);}
            save(a,name,render(view));
        });
    }
    private static Bitmap render(View v){Bitmap b=Bitmap.createBitmap(v.getWidth(),v.getHeight(),Bitmap.Config.ARGB_8888);v.draw(new Canvas(b));return b;}
    private static void save(Context a,String name,Bitmap b){
        File dir=new File(a.getExternalFilesDir(null),"screenshots");assertTrue(dir.isDirectory()||dir.mkdirs());
        try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,out));}catch(IOException e){throw new AssertionError(e);}finally{b.recycle();}
    }
    private static TextView find(View view,String text){
        if(view instanceof TextView&&((TextView)view).getText().toString().equals(text))return (TextView)view;
        if(view instanceof ViewGroup){ViewGroup g=(ViewGroup)view;for(int i=0;i<g.getChildCount();i++){TextView f=find(g.getChildAt(i),text);if(f!=null)return f;}}return null;
    }
    private static EditText editor(View view){
        if(view instanceof EditText)return (EditText)view;
        if(view instanceof ViewGroup){ViewGroup g=(ViewGroup)view;for(int i=0;i<g.getChildCount();i++){EditText f=editor(g.getChildAt(i));if(f!=null)return f;}}return null;
    }
    private static TextView findPrefix(View view,String prefix){
        if(view instanceof TextView&&((TextView)view).getText().toString().startsWith(prefix))return (TextView)view;
        if(view instanceof ViewGroup){ViewGroup g=(ViewGroup)view;for(int i=0;i<g.getChildCount();i++){TextView f=findPrefix(g.getChildAt(i),prefix);if(f!=null)return f;}}return null;
    }
    private static void spinners(View view,List<Spinner> found){if(view instanceof Spinner)found.add((Spinner)view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)spinners(((ViewGroup)view).getChildAt(i),found);}
    private static void waitFor(ActivityScenario<MainActivity> s,String text)throws Exception{
        long until=System.currentTimeMillis()+30000;
        while(System.currentTimeMillis()<until){AtomicBoolean ok=new AtomicBoolean();s.onActivity(a->{TextView v=find(a.getWindow().getDecorView(),text);
                if(v==null)try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("transientDialog");f.setAccessible(true);android.app.Dialog d=(android.app.Dialog)f.get(a);if(d!=null&&d.isShowing())v=find(d.getWindow().getDecorView(),text);}catch(Exception e){throw new AssertionError(e);}
                ok.set(v!=null&&v.isShown());});if(ok.get())return;Thread.sleep(200);}
        fail("Screen did not show "+text);
    }
    private static TextView startsWith(View v,String text){if(v instanceof TextView&&((TextView)v).getText().toString().startsWith(text))return (TextView)v;if(v instanceof android.view.ViewGroup){android.view.ViewGroup g=(android.view.ViewGroup)v;for(int i=0;i<g.getChildCount();i++){TextView f=startsWith(g.getChildAt(i),text);if(f!=null)return f;}}return null;}
    private static void waitStarts(ActivityScenario<MainActivity> s,String text)throws Exception{long until=System.currentTimeMillis()+30000;while(System.currentTimeMillis()<until){java.util.concurrent.atomic.AtomicBoolean ok=new java.util.concurrent.atomic.AtomicBoolean();s.onActivity(a->ok.set(startsWith(a.getWindow().getDecorView(),text)!=null));if(ok.get())return;Thread.sleep(200);}fail("Screen did not show "+text);}
    private static void click(ActivityScenario<MainActivity> s,String text){s.onActivity(a->{TextView v=find(a.getWindow().getDecorView(),text);if(v==null){try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("transientDialog");f.setAccessible(true);android.app.Dialog d=(android.app.Dialog)f.get(a);if(d!=null)v=find(d.getWindow().getDecorView(),text);}catch(Exception e){throw new AssertionError(e);}}assertNotNull(text,v);assertTrue(text,v.performClick());});}
    private static View findDescription(View view,String description){
        CharSequence d=view.getContentDescription();if(d!=null&&description.contentEquals(d))return view;
        if(view instanceof ViewGroup){ViewGroup g=(ViewGroup)view;for(int i=0;i<g.getChildCount();i++){View f=findDescription(g.getChildAt(i),description);if(f!=null)return f;}}return null;
    }
    /** Clicks the nearest clickable ancestor of the text (a chat row). */
    private static void clickRow(ActivityScenario<MainActivity> s,String text){s.onActivity(a->{View v=find(a.getWindow().getDecorView(),text);assertNotNull(text,v);while(v!=null&&!v.isClickable())v=v.getParent() instanceof View?(View)v.getParent():null;assertNotNull(text,v);assertTrue(text,v.performClick());});}
    @SuppressWarnings("deprecation")
    private static void back(ActivityScenario<MainActivity> s)throws Exception{s.onActivity(MainActivity::onBackPressed);Thread.sleep(300);}
    private static void dismiss(ActivityScenario<MainActivity> s)throws Exception{s.onActivity(a->{try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("transientDialog");f.setAccessible(true);android.app.Dialog d=(android.app.Dialog)f.get(a);if(d!=null)d.dismiss();}catch(Exception e){throw new AssertionError(e);}});Thread.sleep(300);}
    private static void clickCard(ActivityScenario<MainActivity> s,String text){s.onActivity(a->{TextView v=find(a.getWindow().getDecorView(),text);assertNotNull(text,v);assertTrue(text,((View)v.getParent()).performClick());});}
}
