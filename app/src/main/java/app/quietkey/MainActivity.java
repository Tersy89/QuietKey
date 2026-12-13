package app.quietkey;

import android.app.AlertDialog;
import android.app.ActivityManager;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.hardware.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import androidx.fragment.app.FragmentActivity;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.FileProvider;
import com.journeyapps.barcodescanner.ScanContract;
import com.journeyapps.barcodescanner.ScanOptions;
import java.io.*;
import java.text.DateFormat;
import java.util.*;
import java.util.concurrent.*;

public final class MainActivity extends FragmentActivity {
    private static final int BG=0xff080f1d, CARD=0xff111e30, LINE=0xff20344b, WHITE=0xffedf5ff, MUTED=0xff93a9bf, GREEN=0xff4be3c1;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler ui=new Handler(Looper.getMainLooper());
    private Vault vault;
    private PasswordLock passwordLock;
    private PinLock pinLock;
    /** First-factor secret (from passphrase or biometrics): awaiting the PIN, and kept while unlocked for security changes. */
    private byte[] pendingSecret,unlockSecret;
    private volatile int session;
    private volatile boolean sessionLocked=true;
    private boolean handoff;private long handoffUntil;
    private android.app.Dialog transientDialog;
    private NearbyJoinDialog nearbyJoin;
    private Protocol.Group nearbyCandidate;
    private android.app.Dialog nearbyConsent;
    private final Set<CompletableFuture<?>> nearbyApprovals=new HashSet<>();
    private BiometricPrompt biometricPrompt;
    private int biometricAttempt;
    private String restoredGroup;
    private final BroadcastReceiver screenLock=new BroadcastReceiver(){public void onReceive(Context c,Intent i){lockNow();}};
    private volatile boolean broken;
    private LinearLayout root,body,nav,chatBar,composer;
    private ScrollView scroll;
    private TextView progress,output;
    private EditText message;
    private Protocol.Group selected;
    private String chatGroup,chatKey,draftKey,sendName,viewTitle,viewText,viewMime,incomingText;
    private Uri sendUri,incomingUri;
    private Bitmap viewImage;
    private MessageRecord viewRecord;
    private String page="messages",ownId,pendingName,capturePurpose,manualAction,manualGroupId,pendingJoinExport,fileGroupId,fileRecipientId,fileAction;
    private boolean busy,foreground;
    private long ttlMillis,preparedExpiresAt;
    private final ArrayList<View> recipientActions=new ArrayList<>();
    private byte[] waitingDigest;
    private Runnable afterPermission;
    private File encryptedFile;
    /** Readable content of the message on screen; memory only, wiped when the viewer closes. */
    private byte[] viewBytes;
    private boolean viewOnce;
    private final LinkedHashSet<String> recipients=new LinkedHashSet<>();
    /** Key-generation randomness: OS + camera digests + motion sensors while unlocked (decision 10). */
    private final Entropy entropy=new Entropy();
    private SensorManager sensors;
    private SensorEventListener motion;
    private ActivityResultLauncher<Intent> capture,saveFile,exportJoin;
    private ActivityResultLauncher<String[]> openFile,importJoin,permissions;
    private ActivityResultLauncher<ScanOptions> qrScanner,relayScanner;
    private ActivityResultLauncher<Uri> takePicture;private ActivityResultLauncher<String> cameraPermission;private File cameraFile;
    /** 2.0.1: a message just handed to another app, waiting for the owner to say whether it went; and the typed text to put back if it didn't. */
    private MessageRecord pendingHandover;private android.text.SpannableStringBuilder pendingDraft;private boolean handingOver;
    /** 2.0.2: the message just handed over, offered for Undo above the composer until the owner moves on. */
    private MessageRecord undoRecord;private android.text.SpannableStringBuilder undoDraft;
    /** 2.1.0 relay: the poller's session and link, its status for the relay page, and how an opened file reached us. */
    private final int[] relayPolling={-1,-1};private final java.util.concurrent.atomic.AtomicReferenceArray<String> relayLink=new java.util.concurrent.atomic.AtomicReferenceArray<>(new String[]{"",""}),relayStatus=new java.util.concurrent.atomic.AtomicReferenceArray<>(new String[]{"",""});private final java.util.concurrent.atomic.AtomicIntegerArray relayRun=new java.util.concurrent.atomic.AtomicIntegerArray(2);private String incomingRoute=MessageRecord.ROUTE_FILE;
    private static final int RELAY_TIMEOUT=15000,RELAY_WAIT=25;
    /** How long Enigma stays unlocked while a message is being handed to Signal, email or another app. */
    private static final long HANDOVER=120000;
    private interface Job<T>{T run()throws Exception;}
    private interface Success<T>{void run(T result)throws Exception;}

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);passwordLock=new PasswordLock(this);pinLock=new PinLock(this);registerReceiver(screenLock,new IntentFilter(Intent.ACTION_SCREEN_OFF));getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if(saved!=null) {
            pendingName=saved.getString("pendingName");capturePurpose=saved.getString("capturePurpose");
            manualAction=saved.getString("manualAction");manualGroupId=saved.getString("manualGroupId");
            fileAction=saved.getString("fileAction");fileGroupId=saved.getString("fileGroupId");fileRecipientId=saved.getString("fileRecipientId");
            page=saved.getString("page","messages");chatGroup=saved.getString("chatGroup");chatKey=saved.getString("chatKey");restoredGroup=saved.getString("selectedGroupId");
            ttlMillis=saved.getLong("ttlMillis",0);
        }
        capture=registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),result->{
            returnedFromHandoff();
            if(result.getResultCode()!=RESULT_OK || result.getData()==null)return;
            byte[] digest=result.getData().getByteArrayExtra("digest");
            returnedFromHandoff();if(vault==null){if(digest!=null)Arrays.fill(digest,(byte)0);error("Unlock and start camera capture again.");return;}captured(digest);
        });
        qrScanner=registerForActivityResult(new ScanContract(),result->{returnedFromHandoff();String code=result.getContents();if(code!=null&&vault!=null&&nearbyJoin!=null&&!nearbyJoin.closed()&&nearbyJoin.recipient())nearbyJoin.bootstrap(code);});
        takePicture=registerForActivityResult(new ActivityResultContracts.TakePicture(),ok->{returnedFromHandoff();tookPhoto(Boolean.TRUE.equals(ok));});
        cameraPermission=registerForActivityResult(new ActivityResultContracts.RequestPermission(),granted->{returnedFromHandoff();if(vault==null)return;if(Boolean.TRUE.equals(granted))takePhotoNow();else error("Enigma needs the camera to take a photo. You can still attach one with +.");});
        relayScanner=registerForActivityResult(new ScanContract(),result->{returnedFromHandoff();String code=result.getContents();if(code!=null&&vault!=null)saveRelay(relayTarget,code,null);});
        permissions=registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(),granted->{returnedFromHandoff();Runnable next=afterPermission;afterPermission=null;if(vault==null||next==null)return;
            if(!granted.isEmpty()&&!granted.containsValue(false))next.run();else error(Build.VERSION.SDK_INT>=33?"Enigma needs Nearby devices permission to run its joining hotspot. Use Same Wi-Fi or By Signal or file instead.":"Android requires Location permission (and Location turned on) for the joining hotspot. Use Same Wi-Fi or By Signal or file instead.");});
        importJoin=registerForActivityResult(new ActivityResultContracts.OpenDocument(),uri->{returnedFromHandoff();if(uri!=null&&vault!=null)importedJoinFile(uri);});
        exportJoin=registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),result->{returnedFromHandoff();if(result.getResultCode()==RESULT_OK&&result.getData()!=null&&result.getData().getData()!=null&&vault!=null)writeJoinExport(result.getData().getData());else pendingJoinExport=null;});
        openFile=registerForActivityResult(new ActivityResultContracts.OpenDocument(),uri->{
            returnedFromHandoff();if(uri!=null){if(vault==null)error("Please choose the file again after initialization.");else pickedFile(uri);}
        });
        saveFile=registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),result->{
            returnedFromHandoff();if(result.getResultCode()==RESULT_OK && result.getData()!=null && result.getData().getData()!=null){if(vault==null){try{DocumentsContract.deleteDocument(getContentResolver(),result.getData().getData());}catch(Exception ignored){}error("Unlock and choose the encrypted file again.");}else exportFile(result.getData().getData());}
        });
        shell();lockScreen();if(saved==null)takeIntent(getIntent());
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);out.putString("pendingName",pendingName);out.putString("capturePurpose",capturePurpose);
        out.putString("manualAction",manualAction);out.putString("manualGroupId",manualGroupId);out.putString("page",page);
        out.putString("fileAction",fileAction);out.putString("fileGroupId",fileGroupId);out.putString("fileRecipientId",fileRecipientId);
        out.putLong("ttlMillis",ttlMillis);out.putString("chatGroup",chatGroup);out.putString("chatKey",chatKey);if(selected!=null)out.putString("selectedGroupId",selected.id);
    }
    private void shell() {
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(20),dp(12),dp(20),dp(12));root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v,insets)->{v.setPadding(dp(20),insets.getSystemWindowInsetTop()+dp(12),dp(20),insets.getSystemWindowInsetBottom()+dp(12));return insets;});
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon=new ImageView(this);icon.setImageResource(R.drawable.ic_enigma);icon.setContentDescription("Enigma shield");header.addView(icon,new LinearLayout.LayoutParams(dp(42),dp(42)));
        LinearLayout brand=column();brand.addView(label("ENIGMA",22,WHITE));header.addView(brand,new LinearLayout.LayoutParams(0,-2,1));
        header.addView(label("● LOCAL",10,GREEN));root.addView(header);
        progress=label("",11,MUTED);root.addView(progress);
        chatBar=new LinearLayout(this);chatBar.setGravity(Gravity.CENTER_VERTICAL);chatBar.setPadding(0,dp(4),0,dp(8));chatBar.setVisibility(View.GONE);root.addView(chatBar);
        scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setClipToPadding(false);
        body=column();body.setPadding(0,dp(12),0,dp(18));scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        composer=column();composer.setPadding(0,dp(6),0,0);composer.setVisibility(View.GONE);root.addView(composer);
        nav=new LinearLayout(this);nav.setPadding(0,dp(8),0,0);root.addView(nav);setContentView(root);
    }
    private void render() {
        if(isDestroyed())return;if(vault==null){lockScreen();return;}
        body.removeAllViews();message=null;output=null;nav.removeAllViews();nav.setVisibility(View.VISIBLE);chatBar.removeAllViews();chatBar.setVisibility(View.GONE);composer.removeAllViews();composer.setVisibility(View.GONE);recipientActions.clear();if(!"viewer".equals(page))closeViewer();
        progress.setText("Working…");progress.setVisibility(busy?View.VISIBLE:View.GONE);
        if(!pinLock.configured()){pinSetup();return;}
        if(vault.legacy){upgrade();return;}
        if(!vault.setupCompleted||vault.identity==null){setup();return;}
        String[] tabs={"messages","groups","identity"},names={"Chats","Groups","Device"};
        for(int i=0;i<tabs.length;i++){
            String tab=tabs[i];Button b=button(names[i],()->{page=tab;render();});b.setTextSize(12);b.setMinWidth(0);b.setMinimumWidth(0);b.setPadding(0,0,0,0);
            boolean active=tab.equals(page) || (tab.equals("messages") && (page.equals("chat") || page.equals("new-chat") || page.equals("receive") || page.equals("viewer"))) || (tab.equals("groups") && (page.equals("members") || page.equals("group-details"))) || (tab.equals("identity") && (page.equals("security") || page.equals("relay")));
            b.setTextColor(active?BG:MUTED);b.setBackground(shape(active?GREEN:CARD,12,0));
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,dp(46),1);p.setMargins(dp(2),0,dp(2),0);nav.addView(b,p);
        }
        switch(page){case "chat":chat();break;case "new-chat":newChatPage();break;case "receive":receive();break;case "viewer":viewer();break;case "groups":groups();break;case "members":memberList();break;case "group-details":groupDetails();break;case "security":securitySettings();break;case "relay":relayPage();break;case "identity":identity();break;default:page="messages";messages();}
        if("chat".equals(page))scroll.post(()->scroll.fullScroll(View.FOCUS_DOWN));else scroll.post(()->scroll.scrollTo(0,0));
    }
    private void setup() {
        title("Set up your device");note("Name your device, then move its camera for five seconds. No video is saved.");
        EditText name=editor("Device name, e.g. Chris's phone",false);name.setText(vault.deviceName.equals("This device")?"":vault.deviceName);limit(name,40);body.addView(name);
        body.addView(primary("Set up with live camera",()->{
            String value=name.getText().toString().trim();if(value.isEmpty()){name.setError("Name this device");return;}
            pendingName=value;capturePurpose="setup";beginHandoff();capture.launch(new Intent(this,CameraActivity.class).putExtra("purpose","setup"));
        }));
        if(!vault.groups.isEmpty()&&vault.identity!=null){
            note("Your existing identity and "+vault.groups.size()+" group(s) will be kept.");
            body.addView(button("Continue with existing groups",()->{
                String value=name.getText().toString().trim();work(()->{vault.deviceName=value.isEmpty()?"This device":value;vault.setupCompleted=true;persist();return true;},ok->{page="messages";render();});
            }));
        }

    }
    private void captured(byte[] digest) {
        String name=pendingName;boolean setup="setup".equals(capturePurpose);
        if(name==null || digest==null){error("Capture interrupted. Start the setup or group capture again.");return;}
        work(()->{
            try {
                entropy.addCamera(digest);
                if(vault.groups.size()>=30)throw new IllegalArgumentException("Maximum 30 groups. Remove an unused group before creating another.");
                if(vault.identity==null)vault.identity=Identity.generate(entropy);
                Protocol.Group group=JoinProtocol.create(setup?"Starter group":name,setup?name:vault.deviceName,vault.identity,vault.pools,entropy);vault.groups.add(group);
                if(setup){vault.deviceName=name;vault.personalGroupId=group.id;vault.setupCompleted=true;vault.setupCapturedAt=System.currentTimeMillis();}
                persist();return group;
            }finally{Arrays.fill(digest,(byte)0);}
        },group->{ownId=vault.identity.fingerprint();selected=group;chooseDefaultRecipient();page=setup?"messages":"groups";capturePurpose=null;render();});
    }
    /** Older vaults (0.6.0 RSA, early 0.7.0 without ML-KEM/ML-DSA) hold keys this version cannot use. Nothing is deleted until the owner confirms. */
    private void upgrade(){
        title("New keys needed");
        note("Enigma "+BuildConfig.VERSION_NAME+" uses new encryption keys with forward secrecy. Groups and messages from earlier versions can't be opened by it. They are still stored, unchanged, on this phone.");
        note("Start fresh to create new keys. Everyone then joins your groups again in person.");
        body.addView(primary("Start fresh",()->reauth("Confirm start fresh",()->transientDialog=new AlertDialog.Builder(this).setTitle("Delete old groups and messages?")
            .setMessage("Your old groups, member keys and message history are deleted from this phone. Your passphrase stays the same. This cannot be undone.")
            .setNegativeButton("Keep for now",null).setPositiveButton("Start fresh",(d,w)->work(()->{vault.startFresh();persist();cleanupHistory(vault);return true;},ok->{ownId=null;selected=null;chooseDefaultRecipient();render();})).show())));
        note("Keep for now: reinstall the earlier Enigma version to read old messages.");
    }
    private void identity() {
        title("About me & my device");note(vault.deviceName+" · Enigma "+BuildConfig.VERSION_NAME);
        note(vault.setupCapturedAt>0?"Device setup complete":"Device setup pending");
        body.addView(primary("How to use Enigma",this::guide));
        body.addView(button("Security & unlock",()->{page="security";render();}));
        body.addView(button("Default way to send: "+(validRoute(vault.defaultRoute)?routeTitle(vault.defaultRoute):"ask each time"),this::defaultRoutePicker));
        body.addView(button(vault.relay.isEmpty()?"Relay server: not set":"Relay server: "+relayAddress()+(relayStatus.get(0).equals("connected")?" · connected":"")+(vault.relay2.isEmpty()?"":" + backup"),()->{page="relay";render();}));
        body.addView(button("My fingerprint",()->transientDialog=new AlertDialog.Builder(this).setTitle("My device fingerprint").setMessage(pretty(ownId)+"\n\nJoining shows check codes; compare this only if someone asks for it.").setPositiveButton("OK",null).show()));
        body.addView(button("Rename this device",()->editName("Device name",vault.deviceName,40,value->work(()->{vault.deviceName=value;for(Protocol.Group g:vault.groups)g.memberNames.put(ownId,value);persist();return true;},ok->render()))));
        if(vault.personalGroupId==null)body.addView(button("Create starter group with camera",()->{pendingName=vault.deviceName;capturePurpose="setup";beginHandoff();capture.launch(new Intent(this,CameraActivity.class).putExtra("purpose","setup"));}));
        body.addView(button("Reset app & delete local data",()->reauth("Confirm reset",this::confirmReset)));
    }
    /**
     * Relay servers for this phone, used for every group (owner request, 2.0.1). 2.1.0 (stage R2):
     * messages travel through them. Anyone with a relay's join link can use it; it carries only
     * end-to-end encrypted packages, can't tell who sent them, and deletes them once collected.
     * 2.2.0: a primary and an optional secondary (backup) relay. The phone collects from both; a
     * message goes through the primary and, if the primary doesn't accept it, through the backup.
     */
    private static final int RELAYS=2;
    private boolean redrawAfterWork;
    /** Which handoff Enigma was paused under: coming back ends that one only, not one started on the way back (e.g. the Wi-Fi prompt after the scanner). */
    private int handoffId,pausedHandoff=-1;
    private int relayTarget=0; // the slot the relay QR scanner fills
    private String relayText(int slot){return vault==null?"":slot==0?vault.relay:vault.relay2;}
    private void setRelayText(int slot,String link){if(slot==0)vault.relay=link;else vault.relay2=link;}
    private RelayLink savedRelay(int slot){try{String t=relayText(slot);return t.isEmpty()?null:RelayLink.parse(t);}catch(RuntimeException e){return null;}}
    private RelayLink savedRelay(){return savedRelay(0);}
    /** This phone's usable relays by slot (primary, backup); null where none is set or it has no access code. */
    private RelayLink[] relays(){RelayLink[] out=new RelayLink[RELAYS];for(int i=0;i<RELAYS;i++){RelayLink l=savedRelay(i);out[i]=l!=null&&l.hasCode()?l:null;}return out;}
    private List<String> relayPins(){List<String> out=new ArrayList<>();for(RelayLink l:relays())out.add(l==null?null:l.pinText());return out;}
    private boolean relayReady(){for(RelayLink l:relays())if(l!=null)return true;return false;}
    private boolean onMyRelay(String fp){String pins=vault.relayPeers.get(fp);for(RelayLink l:relays())if(l!=null&&RelayChoice.on(pins,l.pinText()))return true;return false;}
    private RelayLink relayWithPin(String pin){for(RelayLink l:relays())if(l!=null&&l.pinText().equals(pin))return l;return null;}
    private String relayAddress(){RelayLink l=savedRelay();return l==null?"damaged, set it again":l.address();}
    private static String slotName(int slot){return slot==0?"primary relay":"backup relay";}
    /** Members (in any group here) whose phones said they collect from this relay. */
    private List<String> relayMembers(RelayLink l){
        LinkedHashSet<String> names=new LinkedHashSet<>();if(l==null)return new ArrayList<>(names);String pin=l.pinText();
        for(Protocol.Group g:vault.groups)for(String fp:g.members.keySet())if(!fp.equals(ownId)&&RelayChoice.on(vault.relayPeers.get(fp),pin)&&SealedProtocol.member(g,fp)!=null)names.add(memberName(g,fp));
        return new ArrayList<>(names);
    }
    private void relayPage(){
        title("Relay server");body.addView(button("Back to device",()->{page="identity";render();}));
        note("Your own server for Enigma messages: a computer, a Raspberry Pi or a cloud machine you control. It works alongside Signal and email, not instead of them. One setting for this phone, used by all your groups.");
        relaySection(0);relaySection(1);
        body.addView(label("HOW IT PROTECTS YOU",10,GREEN));
        note("Every message is end-to-end encrypted on your phone before it leaves, as with Signal or email: the relay can't read it. Sending connections carry no identity, so the relay can't tell who sent what. Only your phone can open your mailbox there. Messages are padded to hide their size, kept in the relay's memory only, and deleted once collected. The relay still sees IP addresses, timing and which mailbox gets something.");
    }
    private void scanRelay(int slot){relayTarget=slot;beginHandoff();relayScanner.launch(new ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt(slot==0?"Scan the relay's join QR":"Scan the backup relay's join QR").setBeepEnabled(false).setOrientationLocked(true).setCaptureActivity(SecureCaptureActivity.class));}
    private void relaySection(int slot){
        RelayLink l=savedRelay(slot);
        if(l==null){
            if(slot==0){
                body.addView(primary("Scan the relay's QR code",()->scanRelay(0)));
                body.addView(button("Paste the join link",()->editName("Paste the join link (enigma-relay:1?…)","",600,value->saveRelay(0,value,null))));
                note("Start enigma-relay on the server. It shows a QR code and an enigma-relay:1?… link. Anyone with that link can use the relay, so share it only with people you trust.");
            }else if(savedRelay(0)!=null){
                body.addView(label("BACKUP RELAY",10,GREEN));
                note("Optional: a second relay somewhere else. If the primary doesn't answer, messages go through the backup instead. People you write to need to be on it too.");
                body.addView(button("Scan a backup relay's QR code",()->scanRelay(1)));
                body.addView(button("Paste a backup join link",()->editName("Paste the backup relay's join link","",600,value->saveRelay(1,value,null))));
            }
            return;
        }
        body.addView(label(slot==0?"PRIMARY RELAY":"BACKUP RELAY",10,GREEN));body.addView(label(l.address(),18,WHITE));
        String st=relayStatus.get(slot);
        body.addView(label(st.equals("connected")?"Connected: collecting your messages":st.isEmpty()?"Connecting…":"Not connected: "+st,14,st.equals("connected")?GREEN:MUTED));
        TextView pin=label("Key pin "+l.pinText(),12,MUTED);pin.setTextIsSelectable(true);body.addView(pin);
        if(!l.hasCode())note("This link has no access code. Scan the relay's current join QR again.");
        List<String> who=relayMembers(l);
        note(who.isEmpty()?"On this relay: no one else yet. When someone in your groups joins it, their phone tells yours and they appear here.":"On this relay: "+String.join(", ",who)+".");
        body.addView(slot==0?primary("Test connection",()->testRelay(l)):button("Test connection",()->testRelay(l)));
        if(l.hasCode())body.addView(button(slot==0?"Share this relay (QR)":"Share the backup relay (QR)",()->shareRelay(l,slot)));
        body.addView(button(slot==0?"Change relay":"Change backup relay",()->{if(slot==0)scanRelay(0);else scanRelay(1);}));
        if(slot==1)body.addView(button("Make it the primary relay",()->work(()->{String a=vault.relay;vault.relay=vault.relay2;vault.relay2=a;persist();return true;},ok->{restartRelays();render();})));
        String other=slot==0&&savedRelay(1)!=null?" Your backup relay becomes the primary.":"";
        body.addView(button(slot==0?"Remove relay":"Remove backup relay",()->transientDialog=new AlertDialog.Builder(this).setTitle(slot==0?"Remove this relay?":"Remove the backup relay?").setMessage("Enigma stops collecting from "+l.address()+". Anything still waiting there for you stays until the relay's hold time ends. The relay itself keeps running."+other).setNegativeButton("Keep",null)
            .setPositiveButton("Remove",(d,w)->work(()->{if(slot==0){vault.relay=vault.relay2;vault.relay2="";}else vault.relay2="";persist();return true;},ok->{restartRelays();render();})).show()));
    }
    /**
     * 2.3.0: shows this relay's join QR so another phone can join it from this screen, without going
     * back to the relay computer. It is the same join link the relay prints (address, key pin and
     * access code), so anyone who scans it can use the relay.
     */
    private void shareRelay(RelayLink l,int slot){
        try{
            int side=Math.min(getResources().getDisplayMetrics().widthPixels-dp(96),dp(320));
            com.google.zxing.common.BitMatrix m=QrImage.encode(l.toLink(),side);int w=m.getWidth(),h=m.getHeight();int[] px=new int[w*h];
            for(int y=0;y<h;y++)for(int x=0;x<w;x++)px[y*w+x]=m.get(x,y)?0xff000000:0xffffffff;
            ImageView image=new ImageView(this);image.setImageBitmap(Bitmap.createBitmap(px,w,h,Bitmap.Config.ARGB_8888));image.setAdjustViewBounds(true);image.setContentDescription("Relay join QR");
            LinearLayout box=column();box.setPadding(dp(20),dp(8),dp(20),dp(4));box.addView(image);
            box.addView(label(l.address(),16,WHITE));
            box.addView(label("On the other phone: Enigma → Device → Relay server → "+(slot==0?"Scan the relay's QR code":"Scan a backup relay's QR code")+" (or Change relay), then point it at this code.",13,MUTED));
            box.addView(label("Anyone who scans this can use the relay. Show it only to people you trust. To shut out a code that was shared too widely, type new-code on the relay computer; everyone then scans the new one.",13,MUTED));
            ScrollView scroll=new ScrollView(this);scroll.addView(box);
            transientDialog=new AlertDialog.Builder(this).setTitle(slot==0?"Share this relay":"Share the backup relay").setView(scroll).setPositiveButton("Done",null).show();
        }catch(Exception e){error(e.getMessage()==null?"The QR could not be shown":e.getMessage());}
    }
    private void saveRelay(int slot,String text,String host){
        RelayLink l;try{l=RelayLink.parseAllowingBlankHost(text,host);}catch(IllegalArgumentException e){error(e.getMessage());return;}
        if(l==null){editName("The link has no address. Type the relay computer's address (e.g. 192.168.1.20)","",253,h->saveRelay(slot,text,h));return;}
        RelayLink other=savedRelay(1-slot);
        if(other!=null&&other.pinText().equals(l.pinText())){error("That is already your "+slotName(1-slot)+". A backup needs to be a different relay.");return;}
        RelayLink saved=l;work(()->{setRelayText(slot,saved.toLink());persist();return true;},ok->{page="relay";restartRelays();render();testRelay(saved);});
    }
    private void testRelay(RelayLink l){
        work(()->{try{l.probe(8000);return "";}catch(IOException e){return e.getMessage()==null?"The connection failed":e.getMessage();}},
            failure->{transientDialog=new AlertDialog.Builder(this).setTitle(failure.isEmpty()?"Relay reached":"Relay not reached").setMessage(failure.isEmpty()?"Enigma reached the relay at "+l.address()+" over TLS 1.3, its key matches the QR and it accepted this phone's access code. Your groups are told you're on it, so they can send to you here.":failure).setPositiveButton("OK",null).show();if(failure.isEmpty())restartRelays();});
    }

    // ---------------------------------------------------------------- relay transport (2.1.0; two relays 2.2.0)
    /** Stops the relay pollers (each sees its run number change) and starts them again from the saved relays. */
    private void restartRelays(){for(int i=0;i<RELAYS;i++){relayPolling[i]=-1;relayLink.set(i,"");relayStatus.set(i,"");relayRun.incrementAndGet(i);}startRelay();}
    /** Starts collecting from each relay while Enigma is unlocked. One poller per relay per unlock; locking stops them. */
    private void startRelay(){
        if(vault==null||sessionLocked||!vault.setupCompleted||vault.identity==null)return;
        RelayLink[] all=relays();Identity me=vault.identity;
        for(int i=0;i<RELAYS;i++){
            RelayLink l=all[i];if(l==null){if(!relayLink.get(i).isEmpty()){relayLink.set(i,"");relayRun.incrementAndGet(i);}continue;}
            if(relayPolling[i]==session&&l.toLink().equals(relayLink.get(i)))continue;
            int generation=session,slot=i,run=relayRun.incrementAndGet(i);relayPolling[i]=generation;relayLink.set(i,l.toLink());
            Thread t=new Thread(()->relayLoop(generation,slot,run,l,me),"relay-poll-"+i);t.setDaemon(true);t.start();
        }
    }
    private boolean relayActive(int generation,int slot,int run){return generation==session&&!sessionLocked&&relayRun.get(slot)==run&&!isDestroyed();}
    private void setRelayStatus(int generation,int slot,int run,String status){
        ui.post(()->{if(generation!=session||relayRun.get(slot)!=run||status.equals(relayStatus.get(slot)))return;relayStatus.set(slot,status);if(!busy&&(page.equals("relay")||page.equals("identity")))render();});
    }
    /** Long-polls this phone's mailbox on one relay; opens each package on the worker, then deletes it from the relay. */
    private void relayLoop(int generation,int slot,int run,RelayLink l,Identity me){
        long backoff=5000;boolean announced=false;
        while(relayActive(generation,slot,run)){
            try(RelayLink.Session s=l.mailbox(me,RELAY_TIMEOUT)){
                setRelayStatus(generation,slot,run,"connected");backoff=5000;
                if(!announced){relayJob(generation,()->{announceRelay(l);return true;});announced=true;}
                while(relayActive(generation,slot,run)){
                    for(RelayLink.Item item:s.await(RELAY_WAIT)){
                        if(!relayActive(generation,slot,run))return;
                        byte[] packet;try{packet=RelayLink.unpad(s.get(item.id));}catch(RelayLink.Refused e){continue;}catch(IOException e){if(!relayActive(generation,slot,run))return;throw e;}
                        MessageRecord fresh=relayJob(generation,()->openFromRelay(packet,l));
                        s.done(item.id);
                        ui.post(()->relayArrived(generation,fresh));
                    }
                }
            }catch(CancellationException e){return;}
            catch(Exception e){
                if(!relayActive(generation,slot,run))return;
                Throwable c=e instanceof ExecutionException&&e.getCause()!=null?e.getCause():e;
                if(c instanceof CancellationException)return;
                setRelayStatus(generation,slot,run,c instanceof IOException&&c.getMessage()!=null?c.getMessage():"the connection dropped");
                try{Thread.sleep(backoff);}catch(InterruptedException ie){return;}backoff=Math.min(backoff*2,60000);
            }
        }
    }
    /** Runs on the worker (where the vault is changed) and waits for it; cancelled once Enigma locks. */
    private <T> T relayJob(int generation,Job<T> job)throws Exception{
        Future<T> f=worker.submit(()->{if(generation!=session||sessionLocked||vault==null)throw new CancellationException();return job.run();});
        try{return f.get();}catch(ExecutionException e){if(e.getCause() instanceof CancellationException)throw (CancellationException)e.getCause();throw e;}
    }
    /** Worker. A new message (returned) or null: a note, a copy already here, or something this phone can't open (the relay copy is deleted either way). */
    private MessageRecord openFromRelay(byte[] packet,RelayLink l){
        try{
            Object[] v=openPacket(packet,MessageRecord.ROUTE_RELAY);if(v==null)return null;
            if(v[2] instanceof Bitmap)((Bitmap)v[2]).recycle();if(v[1] instanceof byte[])Arrays.fill((byte[])v[1],(byte)0);
            MessageRecord r=(MessageRecord)v[0];if(!Boolean.TRUE.equals(v[3]))return null;
            Protocol.Group g=group(r.group);
            if(g!=null&&RelayChoice.on(vault.relayPeers.get(r.sender),l.pinText()))try{sendNote(g,Collections.singletonList(r.sender),RelayControl.got(Collections.singletonList(r.id)),l);}catch(Exception ignored){}
            return r;
        }catch(Exception e){if(sessionLocked||vault==null)throw new CancellationException();return null;}
        finally{Arrays.fill(packet,(byte)0);}
    }
    /** UI. Redraws the chat list or chat (a new message, or a receipt or note that changed something); a new message also shows a toast. */
    private void relayArrived(int generation,MessageRecord r){
        if(generation!=session||vault==null)return;
        if(page.equals("messages")||page.equals("chat")){if(busy)redrawAfterWork=true;else render();}
        if(r==null)return;Protocol.Group g=group(r.group);if(g==null)return;
        boolean here=page.equals("chat")&&r.group.equals(chatGroup)&&Inbox.key(r,ownId).equals(chatKey);
        if(!here&&foreground)Toast.makeText(this,Inbox.mentions(r,ownId)?memberName(g,r.sender)+" mentioned you":"New message from "+memberName(g,r.sender),Toast.LENGTH_SHORT).show();
    }
    /** Worker. Tells each member of each group, once per relay, that this phone collects from it. */
    private void announceRelay(RelayLink l)throws Exception{
        String pin=l.pinText();boolean changed=false;
        for(Protocol.Group g:new ArrayList<>(vault.groups)){
            if(System.currentTimeMillis()>=g.expires)continue;
            List<String> need=new ArrayList<>();for(String fp:audience(g,Inbox.EVERYONE))if(!vault.relayTold.contains(fp+"|"+pin))need.add(fp);
            for(int i=0;i<need.size();i+=SealedProtocol.MAX_RECIPIENTS){
                List<String> part=new ArrayList<>(need.subList(i,Math.min(need.size(),i+SealedProtocol.MAX_RECIPIENTS)));
                try{sendNote(g,part,RelayControl.onRelay(pin),l);for(String fp:part)vault.relayTold.add(fp+"|"+pin);changed=true;}catch(Exception ignored){}
            }
        }
        if(changed)persist();
    }
    /** Worker. A note travels like any message: sealed for these members, then left on the relay. */
    private void sendNote(Protocol.Group g,List<String> to,byte[] body,RelayLink l)throws Exception{
        byte[] packet=seal(g,to,new SealedProtocol.Content(RelayControl.NAME,RelayControl.MIME,body,0,false,false,null),new ArrayList<>());
        persist();relayPut(l,g,to,packet);
    }
    /** Worker. Leaves a sealed package for these members' mailboxes, padded. */
    private void relayPut(RelayLink l,Protocol.Group g,List<String> to,byte[] packet)throws Exception{
        byte[] id=java.util.Base64.getUrlDecoder().decode(SealedProtocol.idOf(packet));List<byte[]> boxes=new ArrayList<>();
        for(String fp:to){Identity.Public pub=SealedProtocol.member(g,fp);if(pub==null)throw new SecurityException(memberName(g,fp)+" is no longer in this group");boxes.add(l.mailboxOf(pub.sign));}
        try(RelayLink.Session s=l.send(RELAY_TIMEOUT)){s.put(id,boxes,RelayLink.pad(packet));}
    }
    /** Worker. A relay note from a member: they're on a relay, or a delivery receipt. */
    private void handleNote(Protocol.Group g,SealedProtocol.Opened o){
        RelayControl n;try{n=RelayControl.parse(o.body);}catch(SecurityException e){return;}
        if(n.type.equals(RelayControl.RELAY)){
            vault.relayPeers.put(o.sender,RelayChoice.add(vault.relayPeers.get(o.sender),n.pin));
            RelayLink l=relayWithPin(n.pin);String told=o.sender+"|"+n.pin;
            if(l!=null&&!vault.relayTold.contains(told))try{sendNote(g,Collections.singletonList(o.sender),RelayControl.onRelay(n.pin),l);vault.relayTold.add(told);}catch(Exception ignored){}
        }else for(String id:n.ids)for(int i=0;i<vault.history.size();i++){MessageRecord r=vault.history.get(i);if(r.outgoing&&r.group.equals(g.id)&&r.id.equals(id)&&r.to.contains(o.sender))vault.history.set(i,r.deliveredTo(o.sender));}
    }
    /**
     * Sends a saved message through the relay: no hand-over, and it counts as sent once a relay
     * accepts it (its ACCEPTED reply; that is the ✓). 2.2.0: the primary first (or the relay
     * everyone in the chat is on); if it doesn't accept the message, the backup. If neither does,
     * the owner is offered Signal (or another way); the message stays marked not sent.
     */
    private void sendByRelay(MessageRecord record,android.text.SpannableStringBuilder typed){
        RelayLink[] all=relays();Protocol.Group g=group(record.group);if(g==null)return;
        List<Integer> order=RelayChoice.order(relayPins(),record.to,vault.relayPeers);
        work(()->{
                if(order.isEmpty())return new String[]{"No relay is set. Device → Relay server.",""};
                checkHistoryPacket(record);byte[] packet;try(InputStream in=new FileInputStream(new File(historyDirectory(),record.packet))){ByteArrayOutputStream b=new ByteArrayOutputStream();copy(in,b,SealedProtocol.MAX_CONTENT+1024*1024);packet=b.toByteArray();}
                StringBuilder failures=new StringBuilder();
                try{
                    for(int k=0;k<order.size();k++){
                        int slot=order.get(k);RelayLink l=all[slot];
                        try{relayPut(l,g,record.to,packet);}
                        catch(IOException e){failures.append(failures.length()==0?"":"\n").append(Character.toUpperCase(slotName(slot).charAt(0))).append(slotName(slot).substring(1)).append(": ").append(e.getMessage()==null?"the connection failed":e.getMessage());continue;}
                        MessageRecord x=current(record);if(x!=null){vault.history.set(vault.history.indexOf(x),x.with(MessageRecord.ROUTE_RELAY,true));persist();}
                        return new String[]{"",k==0?"":"Sent through your "+slotName(slot)+" at "+l.address()+". The "+slotName(order.get(0))+" didn't answer."};
                    }
                }finally{Arrays.fill(packet,(byte)0);}
                return new String[]{failures.toString(),""};
            },
            result->{render();
                if(result[0].isEmpty()){if(!result[1].isEmpty())Toast.makeText(this,result[1],Toast.LENGTH_LONG).show();return;}
                MessageRecord now=current(record);if(now==null)return;
                boolean signal=validRoute(MessageRecord.ROUTE_SIGNAL);
                String title=order.isEmpty()?"No relay set":order.size()>1?"Both relays are down":"The relay is down";
                AlertDialog.Builder d=new AlertDialog.Builder(this).setTitle(title).setMessage(result[0]+"\n\nThe message is kept here, marked not sent. "+(signal?"Send it by Signal instead, or tap it later to try the relay again.":"Send it another way, or tap it later to try the relay again."));
                if(signal)d.setPositiveButton("Send by Signal",(x,w)->resend(now,MessageRecord.ROUTE_SIGNAL)).setNegativeButton("Another way",(x,w)->shareHistory(now));
                else d.setPositiveButton("Send another way",(x,w)->shareHistory(now)).setNegativeButton("Remove it",(x,w)->removeMessage(now,typed));
                transientDialog=d.setNeutralButton("Later",null).show();});
    }
    private void relayRetry(MessageRecord r){
        boolean signal=validRoute(MessageRecord.ROUTE_SIGNAL);
        AlertDialog.Builder d=new AlertDialog.Builder(this).setTitle("Not sent yet").setMessage(relays()[1]!=null?"This message didn't reach either of your relays.":"This message didn't reach the relay.").setPositiveButton("Try the relay again",(x,w)->sendByRelay(r,null));
        if(signal)d.setNegativeButton("Send by Signal",(x,w)->resend(r,MessageRecord.ROUTE_SIGNAL));
        transientDialog=d.setNeutralButton("Another way",(x,w)->shareHistory(r)).show();
    }
    /** True when everyone this chat sends to said they collect from one of this phone's relays. */
    private boolean allOnRelay(Protocol.Group g,String key){
        List<String> to=audience(g,key);for(String pin:relayPins())if(RelayChoice.allOn(pin,to,vault.relayPeers))return true;return false;
    }
    /** How the latest incoming message in this chat arrived, if Enigma can reply that way. */
    private String replyRoute(Protocol.Group g,String key){
        List<MessageRecord> items=Inbox.thread(vault.history,g.id,key,ownId);
        for(int i=items.size()-1;i>=0;i--){MessageRecord r=items.get(i);if(r.outgoing)continue;String route=r.route;
            if((route.equals(MessageRecord.ROUTE_RELAY)||route.equals(MessageRecord.ROUTE_SIGNAL)||route.equals(MessageRecord.ROUTE_EMAIL)||route.equals(MessageRecord.ROUTE_TEXT))&&validRoute(route))return route;return null;}
        return null;
    }
    private static String routeFrom(Uri referrer){
        String app=referrer==null?"":referrer.getHost()==null?"":referrer.getHost();
        if(app.equals(SIGNAL))return MessageRecord.ROUTE_SIGNAL;
        if(app.equals("com.google.android.gm")||app.equals("com.microsoft.office.outlook")||app.equals("com.samsung.android.email.provider")||app.equals("com.fsck.k9")||app.equals("ch.protonmail.android")||app.equals("com.yahoo.mobile.client.android.mail")||app.equals("com.android.email"))return MessageRecord.ROUTE_EMAIL;
        return MessageRecord.ROUTE_FILE;
    }
    private void securitySettings(){
        title("Security & unlock");body.addView(button("Back to device",()->{page="identity";render();}));
        body.addView(primary("Lock Enigma now",this::lockNow));body.addView(button("Change app passphrase",this::changePassword));body.addView(button("Change PIN or panic PIN",this::changePin));
        body.addView(button(passwordLock.biometricConfigured()?"Disable biometric unlock":"Enable biometric unlock",()->reauth("Confirm security change",()->{if(passwordLock.biometricConfigured())work(()->{passwordLock.disableBiometric();return true;},ok->render());else biometric(true);})));
        note("Unlocking takes two steps: your passphrase or fingerprint, then your PIN. After "+PinBox.MAX_ATTEMPTS+" wrong PINs, or on the panic PIN, Enigma erases its keys and data. Your passphrase is still required to change security settings, reset or export readable files.");
        try{if(PinBox.DEFAULT_PANIC.equals(pinLock.state().panic))note("Your panic PIN is still "+PinBox.DEFAULT_PANIC+". Anyone who knows the default can erase Enigma; change it.");}catch(Exception ignored){}
    }
    private void groups() {
        title("Groups");body.addView(row(button("Create a group",this::newGroup),button("Join group",this::startJoining)));
        if(vault.groups.isEmpty())note("No groups yet.");
        for(Protocol.Group g:vault.groups){body.addView(button(g.name,()->{selected=g;chooseDefaultRecipient();page="group-details";render();}));note(g.members.size()+" members · "+(isOwner(g)?"You own this group":"Member"));}
    }
    private void groupDetails(){
        Protocol.Group g=selected;if(g==null){page="groups";groups();return;}
        title(g.name);body.addView(button("Back to groups",()->{page="groups";render();}));
        if(isOwner(g)){
            body.addView(primary("Invite new recipient",()->inviteInstructions(g)));
        }
        body.addView(button("Manage members ("+g.members.size()+")",()->{page="members";render();}));
        body.addView(button("Open group chat",()->openChat(g,Inbox.EVERYONE)));
        body.addView(button("Rename this group",()->editName("Group name",g.name,60,value->work(()->{g.name=value;persist();return true;},ok->render()))));
        body.addView(button("Remove group from this device",()->deleteGroup(g)));
    }
    private void newGroup() {editName("Create a group","",60,value->{pendingName=value;capturePurpose="group";beginHandoff();capture.launch(new Intent(this,CameraActivity.class).putExtra("purpose","group"));});}
    private void deleteGroup(Protocol.Group g) {
        transientDialog=new AlertDialog.Builder(this).setTitle("Remove "+g.name+"?").setMessage("This removes its secret, trusted members and replay history from this device. Other members keep their keys. Rejoining resets replay protection.")
            .setNegativeButton("Keep group",null).setPositiveButton("Remove",(d,w)->work(()->{JoiningFlow.cancel(g.id,null,vault.pendingInvites,vault.invitationCache);vault.groups.remove(g);vault.history.removeIf(r->r.group.equals(g.id));if(g.id.equals(vault.personalGroupId))vault.personalGroupId=null;pruneKeys();persist();cleanupHistory(vault);Arrays.fill(g.seed,(byte)0);return true;},ok->{if(selected==g)selected=vault.groups.isEmpty()?null:vault.groups.get(0);closeVerified();encryptedFile=null;chooseDefaultRecipient();render();})).show();
    }
    private boolean isOwner(Protocol.Group g){return ownId!=null && g.owner.equals(ownId);}
    private Protocol.Group group(String id){if(vault!=null)for(Protocol.Group g:vault.groups)if(g.id.equals(id))return g;return null;}
    private void chooseDefaultRecipient(){recipients.clear();}
    private boolean hasRecipient(){if(selected==null||recipients.isEmpty())return false;for(String id:recipients)if(id.equals(ownId)||SealedProtocol.member(selected,id)==null)return false;return true;}
    private void requireRecipient()throws Exception{if(!hasRecipient())throw new SecurityException("Choose at least one other member first");}
    private Button recipientButton(String text,Runnable action){return recipientButton(text,action,true);}
    private Button recipientButton(String text,Runnable action,boolean main){Runnable checked=()->{try{requireRecipient();action.run();}catch(Exception e){error(e.getMessage());}};Button b=main?primary(text,checked):button(text,checked);recipientActions.add(b);b.setEnabled(hasRecipient() && !busy);b.setAlpha(b.isEnabled()?1f:.4f);return b;}
    private void refreshSendActions(){for(View b:recipientActions){b.setEnabled(hasRecipient() && !busy);b.setAlpha(b.isEnabled()?1f:.4f);}}
    private String memberName(Protocol.Group g,String id){if(id.equals(ownId))return "My device";String name=g.memberNames.get(id);return name==null?"Member "+id.substring(0,Math.min(8,id.length())):name;}
    /** Joining: nearby (single QR or NFC tap → Wi-Fi) or manual files. Message encryption is untouched by any of it. */
    private void inviteInstructions(Protocol.Group g){joiningMethods(g);}
    private void startJoining(){joiningMethods(null);}
    private void joiningMethods(Protocol.Group g){
        if(vault==null)return;if(g!=null&&!isOwner(g)){error("Only the group owner can invite");return;}
        ArrayList<String[]> options=new ArrayList<>();ArrayList<Runnable> actions=new ArrayList<>();
        if(g!=null){
            options.add(new String[]{"Nearby: scan or tap","They scan the QR code this phone shows, or hold their phone to the back of this one. Uses a private hotspot."});actions.add(()->withJoinPermission(()->startNearby(g,false)));
            options.add(new String[]{"Nearby on the same Wi-Fi","Use when both phones are already on the same private Wi-Fi."});actions.add(()->startNearby(g,true));
            options.add(new String[]{"By Signal or file: open their request","For someone who is not here. They send a request file, for example in Signal; tapping it there opens it in Enigma too. You both type a passphrase you agreed by voice. Less secure than Nearby."});actions.add(()->manualImport("invite",g));
        }else{
            options.add(new String[]{"Nearby: scan or tap","The owner chooses Invite new recipient → Nearby: scan or tap and shows a QR code. Scan it, or hold the phones back to back."});actions.add(()->startNearby(null,false));
            options.add(new String[]{"By Signal or file: make my request","For an owner who is not here. Agree a passphrase by voice, then send the request file, for example in Signal. Less secure than Nearby."});actions.add(this::manualRequest);
            options.add(new String[]{"By Signal or file: open the invitation","The file the owner sent back. Tapping it in Signal opens it in Enigma too."});actions.add(()->manualImport("join",null));
        }
        choices(g==null?"Join a group":"Invite to "+g.name,options,actions);
    }
    /** App-styled buttons instead of a plain list, so every option looks tappable. */
    private void choices(String heading,List<String[]> options,List<Runnable> actions){choices(heading,options,actions,0);}
    private void choices(String heading,List<String[]> options,List<Runnable> actions,int highlighted){
        ScrollView scroll=new ScrollView(this);LinearLayout list=column();list.setPadding(dp(20),dp(4),dp(20),dp(4));scroll.addView(list);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(heading).setView(scroll).setNegativeButton("Cancel",null).create();
        for(int i=0;i<options.size();i++){Runnable action=actions.get(i);Runnable chosen=()->{dialog.dismiss();action.run();};
            list.addView(i==highlighted?primary(options.get(i)[0],chosen):button(options.get(i)[0],chosen));list.addView(label(options.get(i)[1],12,MUTED));}
        transientDialog=dialog;dialog.show();
    }
    private String[] joinPermissions(){return Build.VERSION.SDK_INT>=33?new String[]{"android.permission.NEARBY_WIFI_DEVICES"}:new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,android.Manifest.permission.ACCESS_COARSE_LOCATION};}
    /** Android gates the local-only hotspot (and on some versions Wi-Fi network requests) on this permission. */
    private void withJoinPermission(Runnable action){
        boolean granted=true;for(String p:joinPermissions())if(ContextCompat.checkSelfPermission(this,p)!=android.content.pm.PackageManager.PERMISSION_GRANTED)granted=false;
        if(granted){action.run();return;}afterPermission=action;beginHandoff();permissions.launch(joinPermissions());
    }
    String ownFingerprint(){return ownId;}
    private void startNearby(Protocol.Group g,boolean sameWifi){
        if(vault==null||busy)return;stopNearby();
        if(g!=null){openNearby(g,sameWifi,null);return;}
        work(()->{vault.joiningRequest=JoiningFlow.request(vault.identity,vault.pools,entropy,vault.deviceName,vault.joiningRequest,vault.pairingUsed,true);vault.joiningKey="";persist();return vault.joiningRequest;},request->openNearby(null,false,request));
    }
    private void openNearby(Protocol.Group g,boolean sameWifi,String request){
        final NearbyJoinDialog[] holder=new NearbyJoinDialog[1];
        NearbyJoinDialog.Callbacks callbacks=new NearbyJoinDialog.Callbacks(){
            private <T> CompletableFuture<T> pending(){CompletableFuture<T> future=new CompletableFuture<>();ui.post(()->{if(!active())future.completeExceptionally(new SecurityException("Joining closed"));else nearbyApprovals.add(future);});return future;}
            private boolean active(){return nearbyJoin==holder[0]&&!holder[0].closed()&&vault!=null&&!sessionLocked&&foreground;}
            public CompletableFuture<String> invite(String packet,String check){CompletableFuture<String> result=pending();ui.post(()->{if(!active()){result.completeExceptionally(new SecurityException("Unlock and retry"));return;}
                work(()->{try{if(g==null||!isOwner(g))throw new SecurityException("Only the owner can invite");return JoinProtocol.parseRequest(packet);}catch(Exception e){result.completeExceptionally(e);throw e;}},r->{
                    if(!active()||result.isDone())return;
                    nearbyConsent=transientDialog=new AlertDialog.Builder(MainActivity.this).setTitle("Invite "+r.name+"?").setMessage("Check code\n"+check+"\n\nThe other phone must show exactly this code. If it differs, tap Decline: someone else connected.\n\nAdd this device to "+g.name+".\n\nDevice fingerprint\n"+pretty(r.key.fingerprint()))
                    .setNegativeButton("Decline",(d,w)->{result.completeExceptionally(new SecurityException("Owner declined"));holder[0].failure("Invitation declined.");})
                    .setOnCancelListener(d->result.completeExceptionally(new SecurityException("Owner cancelled")))
                    .setPositiveButton("Codes match · Invite",(d,w)->{if(!active()){result.completeExceptionally(new SecurityException("Joining closed"));return;}work(()->{try{String grant=JoiningFlow.invite(g,packet,vault.identity,vault.pools,entropy,vault.pairingUsed,vault.pendingInvites,vault.invitationCache);persist();return grant;}catch(Exception e){result.completeExceptionally(e);throw e;}},grant->{selected=g;result.complete(grant);});}).show();
                });});return result;
            }
            public CompletableFuture<String> accept(String invitation,String check,JoinBootstrap pinned){CompletableFuture<String> result=pending();ui.post(()->{if(!active()){result.completeExceptionally(new SecurityException("Unlock and retry"));return;}
                work(()->{try{if(vault.joiningRequest.isEmpty()||!vault.joiningRequest.equals(request))throw new SecurityException("Joining session changed");JoinProtocol.Request r=JoinProtocol.parseRequest(request);if(vault.pairingUsed.contains(r.id)||vault.pairingUsed.size()>=10000)throw new SecurityException("Joining request unavailable");
                    Protocol.Group candidate=JoinProtocol.accept(invitation,request,vault.identity,vault.pools);
                    try{pinned.requireOwner(candidate.owner);}catch(SecurityException e){Arrays.fill(candidate.seed,(byte)0);throw e;}
                    if(group(candidate.id)!=null||vault.groups.size()>=30){Arrays.fill(candidate.seed,(byte)0);throw new SecurityException("Group already exists or group limit reached; history was preserved");}return candidate;
                }catch(Exception e){result.completeExceptionally(e);throw e;}},candidate->{if(!active()||result.isDone()){Arrays.fill(candidate.seed,(byte)0);return;}nearbyCandidate=candidate;
                    nearbyConsent=transientDialog=new AlertDialog.Builder(MainActivity.this).setTitle("Join "+candidate.name+"?").setMessage("Check code\n"+check+"\n\nThe owner's phone must show this same code. The invitation is signed by the phone whose code you scanned.\n\n"+candidate.members.size()+" member public keys will be added together.\n\nOwner fingerprint\n"+pretty(candidate.owner))
                    .setNegativeButton("Decline",(d,w)->{Arrays.fill(candidate.seed,(byte)0);nearbyCandidate=null;result.completeExceptionally(new SecurityException("Recipient declined"));holder[0].failure("Joining declined. No group was saved on this phone.");})
                    .setOnCancelListener(d->{Arrays.fill(candidate.seed,(byte)0);nearbyCandidate=null;result.completeExceptionally(new SecurityException("Recipient cancelled"));})
                    .setPositiveButton("Join group",(d,w)->{if(!active()){result.completeExceptionally(new SecurityException("Joining closed"));return;}work(()->{try{return commitJoin(candidate,request);}catch(Exception e){result.completeExceptionally(e);throw e;}},receipt->{nearbyCandidate=null;selected=candidate;chooseDefaultRecipient();page="groups";holder[0].markCommitted();result.complete(receipt);});}).show();
                });});return result;
            }
            public CompletableFuture<Void> receipt(String packet){CompletableFuture<Void> result=pending();ui.post(()->{if(!active()){result.completeExceptionally(new SecurityException("Unlock and retry"));return;}work(()->{try{if(g==null)throw new SecurityException("No owner group");JoinProtocol.receiptMember(g,packet,vault.pendingInvites,vault.pools);vault.invitationCache.entrySet().removeIf(e->!vault.pendingInvites.containsKey(e.getKey()));persist();return true;}catch(Exception e){result.completeExceptionally(e);throw e;}},ok->result.complete(null));});return result;}
            public void scanQr(){beginHandoff(JoinProtocol.WINDOW);qrScanner.launch(new ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Scan the owner's joining code").setBeepEnabled(false).setOrientationLocked(true).setCaptureActivity(SecureCaptureActivity.class));}
            public void needPermission(Runnable retry){withJoinPermission(retry);}
            public void handoff(boolean start){if(start)beginHandoff(90000);else if(handoff)returnedFromHandoff();}
            public void finished(){if(vault!=null){page=g==null?"groups":"group-details";render();}}
            public void stopped(){if(nearbyJoin==holder[0])stopNearby();}
            public void transportStopped(){if(nearbyJoin==holder[0])cancelNearbyApprovals();}
        };
        holder[0]=new NearbyJoinDialog(this,g!=null,sameWifi,request,callbacks);nearbyJoin=holder[0];nearbyJoin.show();
    }
    /** Commits a verified, confirmed invitation and returns the signed receipt. Runs on the worker. */
    private String commitJoin(Protocol.Group candidate,String request)throws Exception{
        JoinProtocol.Request r=JoinProtocol.parseRequest(request);if(!request.equals(vault.joiningRequest)||vault.pairingUsed.contains(r.id))throw new SecurityException("Joining session changed. Start again.");
        if(group(candidate.id)!=null||vault.groups.size()>=30)throw new SecurityException("Group cannot be added");String receipt=JoinProtocol.receipt(candidate,r.id,vault.identity,vault.pools,entropy);vault.groups.add(candidate);vault.pairingUsed.add(r.id);vault.joiningRequest="";vault.joiningKey="";persist();return receipt;
    }
    private void cancelNearbyApprovals(){for(CompletableFuture<?> approval:nearbyApprovals)approval.completeExceptionally(new SecurityException("Joining closed"));nearbyApprovals.clear();if(nearbyConsent!=null){nearbyConsent.dismiss();nearbyConsent=null;}Protocol.Group candidate=nearbyCandidate;Vault current=vault;nearbyCandidate=null;if(candidate!=null&&!worker.isShutdown())worker.execute(()->{if(current==null||!current.groups.contains(candidate))Arrays.fill(candidate.seed,(byte)0);});}
    private void stopNearby(){NearbyJoinDialog previous=nearbyJoin;nearbyJoin=null;if(previous!=null){previous.close();if(previous.isShowing())previous.dismiss();}cancelNearbyApprovals();}

    // Remote joining by file (Signal, email, USB): the same signed request and recipient-encrypted invitation, with a CPace exchange keyed by a passphrase both people agreed by voice wrapped around the invitation (JoinPhrase). The first verified message confirms joining.
    private static final String REMOTE_NOTE="Less secure than Nearby joining, because it relies on the passphrase. See SECURITY.md, \"Remote joining by file\".";
    private void manualRequest(){
        String[] names={"1 hour","1 day","7 days","30 days"},hints={"If the owner will answer straight away.","If the owner will answer today.","The usual choice.","If the owner may take a while."};
        ArrayList<String[]> options=new ArrayList<>();ArrayList<Runnable> actions=new ArrayList<>();
        for(int i=0;i<names.length;i++){long window=JoinProtocol.FILE_WINDOWS[i];String name=names[i];options.add(new String[]{name,hints[i]});actions.add(()->manualRequest(window,name));}
        choices("How long should your request last?",options,actions,2);
    }
    private void manualRequest(long window,String lasts){
        askPhrase("Join by Signal or file","Agree a passphrase with the group owner on a call or in person, at least "+JoinPhrase.MIN_WORDS+" words. Do not send it in the same chat as the files.\n\nYou both type it. The invitation opens only if both passphrases match, and a passphrase works once.","Continue",phrase->
            work(()->{String request=JoinProtocol.request(vault.identity,vault.pools,entropy,vault.deviceName,window);String[] made=JoinPhrase.request(phrase,request,entropy);
                vault.joiningRequest=request;vault.joiningKey=made[1];persist();return made[0];},
                packet->shareJoin("enigma-join-request.enigma",packet,"Request ready","Send this file to the group owner, for example in Signal. It holds only your public keys and device name.\n\nThey open it in Enigma, type the passphrase and send back an invitation. Tap that file to open it in Enigma.\n\nThe request lasts "+lasts+" and works once. If the invitation does not open, the request is cancelled and you start again with a new passphrase.")));
    }
    private void manualImport(String action,Protocol.Group g){manualAction=action;manualGroupId=g==null?null:g.id;beginHandoff();importJoin.launch(new String[]{"text/plain","application/octet-stream","*/*"});}
    private void importedJoinFile(Uri uri){
        String action=manualAction;Protocol.Group g=group(manualGroupId);
        work(()->{try(InputStream in=getContentResolver().openInputStream(uri)){if(in==null)throw new IOException("Could not open that file");ByteArrayOutputStream bytes=new ByteArrayOutputStream();copy(in,bytes,JoinProtocol.MAX_INVITATION+1000);return Packets.clean(new String(bytes.toByteArray(),java.nio.charset.StandardCharsets.US_ASCII));}},
            packet->{if("join".equals(action))manualJoin(packet);else if(g!=null&&"invite".equals(action))manualInvite(g,packet);else error("Joining interrupted. Start again from Groups.");});
    }
    /** A joining file opened from Signal or another app: a request goes to an owned group, an invitation to this phone's waiting request. */
    private void openJoinFile(String packet){
        if(JoinPhrase.isInvitation(packet)){manualJoin(packet);return;}
        String inside;try{inside=JoinPhrase.requestInside(packet);}catch(Exception e){error(e.getMessage());return;}
        if(!inside.startsWith(JoinProtocol.REQUEST)){error("That is not an Enigma joining file.");return;}
        ArrayList<Protocol.Group> owned=new ArrayList<>();for(Protocol.Group g:vault.groups)if(isOwner(g))owned.add(g);
        if(owned.isEmpty()){error("This is a request to join a group, but this phone owns no group. Create a group, then open the file again.");return;}
        if(owned.size()==1){manualInvite(owned.get(0),packet);return;}
        ArrayList<String[]> options=new ArrayList<>();ArrayList<Runnable> actions=new ArrayList<>();
        for(Protocol.Group g:owned){options.add(new String[]{g.name,g.members.size()+" members"});actions.add(()->manualInvite(g,packet));}
        choices("Invite to which group?",options,actions);
    }
    private void manualInvite(Protocol.Group g,String packet){
        String request;try{request=JoinPhrase.requestInside(packet);}catch(Exception e){error(e.getMessage());return;}
        if(!request.startsWith(JoinProtocol.REQUEST)){error("That is not an Enigma joining request file.");return;}
        work(()->JoinProtocol.parseRequest(request),r->
            askPhrase("Invite "+r.name+" to "+g.name+"?","Type the passphrase you agreed with them. Enigma cannot tell here whether it matches: the invitation opens on their phone only if they typed the same one. A passphrase works once.\n\nDevice fingerprint\n"+pretty(r.key.fingerprint()),"Invite",phrase->
                work(()->{String added=JoinPhrase.claim(vault.joinPhrasesUsed,phrase,r.id),grant;
                    try{grant=JoiningFlow.invite(g,request,vault.identity,vault.pools,entropy,vault.pairingUsed,vault.pendingInvites,vault.invitationCache);}catch(Exception e){if(added!=null)vault.joinPhrasesUsed.remove(added);throw e;}
                    try{return JoinPhrase.invitation(phrase,packet,grant,entropy);}finally{persist();}},
                    file->{selected=g;chooseDefaultRecipient();page="group-details";render();shareJoin("enigma-invitation.enigma",file,"Invitation ready","Send this file back to "+r.name+", for example in Signal. It opens only on their phone, and only if they typed the same passphrase.\n\nThey show as Invited until their first message reaches you. If they say it did not open, remove them in Manage members and start again with a new passphrase.");})));
    }
    private void manualJoin(String packet){
        try{if(!JoinPhrase.isInvitation(packet)){JoinPhrase.requestInside(packet);error("That is not an Enigma invitation file.");return;}}catch(Exception e){error(e.getMessage());return;}
        work(()->{if(vault.joiningRequest.isEmpty()||vault.joiningKey.isEmpty())throw new SecurityException("This phone has no request waiting. Make one first: Groups → Join group → By Signal or file.");String request=vault.joiningRequest;JoinProtocol.Request r=JoinProtocol.parseRequest(request);
            if(vault.pairingUsed.contains(r.id))throw new SecurityException("This request was already used. Make a fresh request.");
            String invitation;try{invitation=JoinPhrase.open(vault.joiningKey,request,packet);}
            // One try: a failed open may be someone's passphrase guess, so the request is cancelled before anything else is tried against it.
            catch(JoinPhrase.WrongPhrase e){vault.pairingUsed.add(r.id);vault.joiningRequest="";vault.joiningKey="";persist();throw new SecurityException(e.getMessage()+"\n\nFor safety this request is now cancelled. Agree a new passphrase with the owner and make a new request. Ask them to remove the old invitation in Manage members.");}
            Protocol.Group candidate=JoinProtocol.accept(invitation,request,vault.identity,vault.pools);
            if(group(candidate.id)!=null||vault.groups.size()>=30){Arrays.fill(candidate.seed,(byte)0);throw new SecurityException("Group already exists or group limit reached; history was preserved");}
            return new Object[]{candidate,request};
        },value->{Protocol.Group candidate=(Protocol.Group)value[0];String request=(String)value[1];
            transientDialog=new AlertDialog.Builder(this).setTitle("Join "+candidate.name+"?").setMessage("This invitation opened with your passphrase, so it came from someone who knows it.\n\n"+candidate.members.size()+" member public keys will be added together.\n\nOwner fingerprint\n"+pretty(candidate.owner))
                .setNegativeButton("Decline",(d,w)->Arrays.fill(candidate.seed,(byte)0)).setOnCancelListener(d->Arrays.fill(candidate.seed,(byte)0))
                .setPositiveButton("Join",(d,w)->work(()->commitJoin(candidate,request),receipt->{selected=candidate;chooseDefaultRecipient();page="groups";render();
                    transientDialog=new AlertDialog.Builder(this).setTitle("Joined "+candidate.name).setMessage("Group details and member keys are ready. Send the owner a message: when it reaches them, they see you as Joined.").setPositiveButton("Done",null).show();})).show();});
    }
    private void askPhrase(String title,String explanation,String go,NameAction action){
        LinearLayout view=column();view.setPadding(dp(20),dp(4),dp(20),0);view.addView(label(explanation,14,MUTED));
        EditText phrase=editor("Passphrase, e.g. orange tiger harbour nine",false);limit(phrase,200);view.addView(phrase);view.addView(label(REMOTE_NOTE,12,MUTED));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(title).setView(view).setNegativeButton("Cancel",null).setPositiveButton(go,null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{String value=phrase.getText().toString();try{JoinPhrase.requireStrong(value);}catch(Exception e){phrase.setError(e.getMessage());return;}phrase.setText("");dialog.dismiss();action.run(value);}));
        transientDialog=dialog;dialog.show();
    }
    private void shareJoin(String name,String packet,String title,String explanation){
        transientDialog=new AlertDialog.Builder(this).setTitle(title).setMessage(explanation)
            .setPositiveButton("Share",(d,w)->work(()->{File directory=new File(getCacheDir(),"encrypted");if(!directory.exists()&&!directory.mkdirs())throw new IOException("Could not prepare file storage");File file=new File(directory,name);
                try(OutputStream out=new FileOutputStream(file)){out.write(packet.getBytes(java.nio.charset.StandardCharsets.US_ASCII));}return file;},file->{beginHandoff(JoinProtocol.WINDOW);Uri uri=FileProvider.getUriForFile(this,getPackageName()+".files",file);
                Intent share=new Intent(Intent.ACTION_SEND).setType("application/octet-stream").putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);share.setClipData(ClipData.newRawUri(name,uri));startActivity(Intent.createChooser(share,title));}))
            .setNeutralButton("Save file",(d,w)->{pendingJoinExport=packet;beginHandoff();exportJoin.launch(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,name));}).setNegativeButton("Close",null).show();
    }
    private void writeJoinExport(Uri uri){
        String packet=pendingJoinExport;pendingJoinExport=null;if(packet==null)return;
        work(()->{try(OutputStream out=getContentResolver().openOutputStream(uri,"wt")){if(out==null)throw new IOException("Could not write that file");out.write(packet.getBytes(java.nio.charset.StandardCharsets.US_ASCII));}return true;},ok->Toast.makeText(this,"Saved. Copy it to the other phone.",Toast.LENGTH_LONG).show());
    }
    private void memberList() {
        Protocol.Group g=selected;if(g==null){page="groups";groups();return;}
        title(g.name+" members");body.addView(button("Back to group",()->{page="group-details";render();}));
        for(String id:new ArrayList<>(g.members.keySet())){
            LinearLayout card=card();card.addView(label(memberName(g,id)+(id.equals(g.owner)?" · owner":" · "+g.memberStatus.getOrDefault(id,"Member")),18,WHITE));card.addView(label(pretty(id),12,MUTED));
            if(!id.equals(ownId)){
                if(SealedProtocol.member(g,id)!=null)card.addView(button("Message "+memberName(g,id),()->openChat(g,id)));
                card.addView(button("Name this member",()->editName("Member name",g.memberNames.getOrDefault(id,""),40,value->work(()->{g.memberNames.put(id,value);persist();return true;},ok->render()))));
                if(!id.equals(g.owner))card.addView(button("Remove local trust",()->transientDialog=new AlertDialog.Builder(this).setTitle("Remove local trust?").setMessage("This device will stop accepting this member's signatures and offering them as a recipient. Their existing group key is not revoked. Create a new group to replace a shared group secret.").setNegativeButton("Cancel",null).setPositiveButton("Remove",(d,w)->work(()->{JoiningFlow.cancel(g.id,id,vault.pendingInvites,vault.invitationCache);g.members.remove(id);g.memberNames.remove(id);g.memberStatus.remove(id);g.blocked.add(id);if(isOwner(g))JoinProtocol.signRoster(g,vault.identity,vault.pools,entropy,Collections.emptyMap());pruneKeys();persist();return true;},ok->{chooseDefaultRecipient();render();})).show()));
            }body.addView(card);
        }
    }
    // ---- Chats (2.0.0): each group's group chat, plus direct and small chats. Every route (Signal, email, file, text) lands in the same thread. ----
    private static final String SIGNAL="org.thoughtcrime.securesms";
    private static final int[][] AVATARS={{0xff1d4e43,0xff9fe1cb},{0xff3c3489,0xffcecbf6},{0xff633806,0xfffac775},{0xff712b13,0xfff5c4b3},{0xff0c447c,0xffb5d4f4}};
    /** Readable typed messages shown in bubbles; memory only, cleared on lock. */
    private final HashMap<String,String> texts=new HashMap<>();
    /** Small photo previews for bubbles; memory only, cleared on lock. */
    private final LinkedHashMap<String,Bitmap> thumbs=new LinkedHashMap<>();
    private final ExecutorService thumbWorker=Executors.newSingleThreadExecutor();
    private android.text.SpannableStringBuilder draft=new android.text.SpannableStringBuilder();

    /** 2.4.0: people picked on the New chat screen (fingerprints). */
    private final LinkedHashSet<String> chatPicks=new LinkedHashSet<>();
    private void newChat(){if(vault.groups.isEmpty())return;chatPicks.clear();page="new-chat";render();}
    private void openChat(Protocol.Group g,String key){undoRecord=null;undoDraft=null;chatGroup=g.id;chatKey=key;selected=g;if(!key.equals(draftKey)){draft=new android.text.SpannableStringBuilder();sendUri=null;sendName=null;dropCameraFiles();draftKey=key;}page="chat";render();}
    /** Groups (in this phone's order) that every one of these people is in. */
    private List<Protocol.Group> commonGroups(Collection<String> people){
        List<Protocol.Group> out=new ArrayList<>();
        for(Protocol.Group g:vault.groups){boolean all=true;for(String fp:people)if(fp.equals(ownId)||SealedProtocol.member(g,fp)==null){all=false;break;}if(all)out.add(g);}
        return out;
    }
    /**
     * 2.4.0 (owner request: make it simple). One list: tap a group to message everyone in it, or tick
     * one or more people and tap the button at the bottom. A chat lives inside one group, so people
     * who share no group with those already ticked are greyed out.
     */
    private void newChatPage(){
        body.addView(button("Back to chats",()->{page="messages";render();}));title("New chat");
        note("Tap a group to message everyone in it, or tick one or more people.");
        body.addView(label("GROUPS",10,GREEN));
        for(Protocol.Group g:vault.groups)body.addView(pickRow(avatar(g,Inbox.EVERYONE,44),g.name,"Everyone · "+g.members.size()+" members",null,()->openChat(g,Inbox.EVERYONE)));
        LinkedHashMap<String,List<Protocol.Group>> people=new LinkedHashMap<>();
        for(Protocol.Group g:vault.groups)for(String fp:g.members.keySet())if(!fp.equals(ownId)&&SealedProtocol.member(g,fp)!=null)people.computeIfAbsent(fp,k->new ArrayList<>()).add(g);
        chatPicks.retainAll(people.keySet());
        body.addView(label("PEOPLE",10,GREEN));
        if(people.isEmpty()){note("No one else yet. Invite someone from Groups first.");return;}
        for(Map.Entry<String,List<Protocol.Group>> e:people.entrySet()){
            String fp=e.getKey();Protocol.Group home=e.getValue().get(0);String name=memberName(home,fp);boolean picked=chatPicks.contains(fp);
            List<String> with=new ArrayList<>(chatPicks);with.add(fp);boolean possible=picked||chatPicks.isEmpty()||!commonGroups(with).isEmpty();
            List<String> groupNames=new ArrayList<>();for(Protocol.Group g:e.getValue())groupNames.add(g.name);
            String sub=possible?"In "+String.join(", ",groupNames):"Not in a group with everyone you ticked";
            TextView tick=new TextView(this);tick.setText(picked?"✓":"");tick.setGravity(Gravity.CENTER);tick.setTextColor(BG);tick.setTextSize(16);tick.setTypeface(null,Typeface.BOLD);tick.setBackground(picked?shape(GREEN,14,0):shape(BG,14,possible?MUTED:LINE));
            View row=pickRow(avatar(home,Inbox.key(Collections.singletonList(fp),false),44),name,sub,tick,()->{
                if(!possible){Toast.makeText(this,name+" isn't in a group with everyone you ticked. A chat stays inside one group.",Toast.LENGTH_LONG).show();return;}
                if(picked)chatPicks.remove(fp);else chatPicks.add(fp);int y=scroll.getScrollY();render();scroll.post(()->scroll.scrollTo(0,y));});
            row.setAlpha(possible?1f:.45f);if(picked)row.setSelected(true);body.addView(row);
        }
        if(chatPicks.isEmpty())return;
        List<Protocol.Group> common=commonGroups(chatPicks);if(common.isEmpty()){chatPicks.clear();return;}
        Protocol.Group g=common.contains(selected)?selected:common.get(0);
        List<String> names=new ArrayList<>();for(String fp:chatPicks)names.add(memberName(g,fp));
        String label="Chat with "+String.join(", ",names)+(common.size()>1||vault.groups.size()>1?" · "+g.name:"");
        composer.setVisibility(View.VISIBLE);Button go=primary(label,()->openChat(g,Inbox.key(chatPicks,false)));go.setContentDescription("Start chat");composer.addView(go);
    }
    /** A row on the New chat screen: avatar, name, a line under it and, for people, a tick on the right. */
    private View pickRow(View avatar,String name,String sub,View tick,Runnable tap){
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(0,dp(8),0,dp(8));row.addView(avatar);
        LinearLayout col=column();TextView n=tight(label(name,17,WHITE));n.setSingleLine(true);n.setEllipsize(android.text.TextUtils.TruncateAt.END);col.addView(n);
        TextView s=tight(label(sub,13,MUTED));s.setSingleLine(true);s.setEllipsize(android.text.TextUtils.TruncateAt.END);col.addView(s);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);p.setMargins(dp(12),0,dp(8),0);row.addView(col,p);
        if(tick!=null)row.addView(tick,new LinearLayout.LayoutParams(dp(28),dp(28)));
        row.setClickable(true);row.setContentDescription(name);row.setOnClickListener(v->tap.run());return row;
    }
    private void messages() {
        LinearLayout head=new LinearLayout(this);head.setGravity(Gravity.CENTER_VERTICAL);TextView t=label("Chats",27,WHITE);t.setTypeface(null,Typeface.BOLD);head.addView(t,new LinearLayout.LayoutParams(0,-2,1));
        if(!vault.groups.isEmpty()){head.addView(pill("Open received",()->{page="receive";render();}));head.addView(pill("New chat",this::newChat));}
        body.addView(head);
        if(vault.groups.isEmpty()){note("Create or join a group to start.");body.addView(primary("Set up a group",()->{page="groups";render();}));return;}
        List<Inbox.Chat> chats=Inbox.chats(vault.history,ownId);
        body.addView(label("GROUP CHATS",10,GREEN));
        List<Protocol.Group> ordered=new ArrayList<>(vault.groups);ordered.sort((a,b)->Long.compare(lastTime(chats,b.id),lastTime(chats,a.id)));
        for(Protocol.Group g:ordered)body.addView(chatRow(g,Inbox.EVERYONE,find(chats,g.id,Inbox.EVERYONE)));
        body.addView(label("DIRECT AND SMALL CHATS",10,GREEN));int shown=0;
        for(Inbox.Chat c:chats){if(c.everyone)continue;Protocol.Group g=group(c.group);if(g==null)continue;body.addView(chatRow(g,c.key,c));shown++;}
        if(shown==0)note("None yet. Tap New chat, or Message on a member in Groups.");
        note("Messages are kept encrypted inside Enigma: the latest 200 items / 150 MB. Tap Open received for a file or text someone sent you; tapping an .enigma file in Signal or email opens it here too.");
    }
    private static Inbox.Chat find(List<Inbox.Chat> chats,String group,String key){for(Inbox.Chat c:chats)if(c.group.equals(group)&&c.key.equals(key))return c;return null;}
    private static long lastTime(List<Inbox.Chat> chats,String group){Inbox.Chat c=find(chats,group,Inbox.EVERYONE);return c==null?0:c.last().createdAt;}
    private View chatRow(Protocol.Group g,String key,Inbox.Chat c){
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(0,dp(8),0,dp(8));
        row.addView(avatar(g,key,44));
        LinearLayout col=column();LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);
        TextView name=tight(label(chatName(g,key),17,WHITE));name.setSingleLine(true);name.setEllipsize(android.text.TextUtils.TruncateAt.END);top.addView(name,new LinearLayout.LayoutParams(0,-2,1));
        if(c!=null)top.addView(tight(label(shortWhen(c.last().createdAt),11,MUTED)));col.addView(top);
        boolean mentioned=c!=null&&Inbox.mentions(c.last(),ownId);
        TextView preview=tight(label(c==null?"No messages yet":preview(g,key,c.last()),14,mentioned?GREEN:MUTED));preview.setSingleLine(true);preview.setEllipsize(android.text.TextUtils.TruncateAt.END);col.addView(preview);
        col.addView(tight(label(chatSubtitle(g,key),11,MUTED)));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);p.setMargins(dp(12),0,0,0);row.addView(col,p);
        row.setClickable(true);row.setContentDescription(chatName(g,key));row.setOnClickListener(v->openChat(g,key));return row;
    }
    private String chatName(Protocol.Group g,String key){if(Inbox.EVERYONE.equals(key))return g.name;List<String> names=new ArrayList<>();for(String id:Inbox.people(key))names.add(memberName(g,id));return String.join(", ",names);}
    private String chatSubtitle(Protocol.Group g,String key){
        if(Inbox.EVERYONE.equals(key))return "Group chat · everyone · "+g.members.size()+" members";
        int n=Inbox.people(key).size();return (n==1?"Direct · only you two":n+1+" people")+" · "+g.name;
    }
    private TextView avatar(Protocol.Group g,String key,int size){
        boolean group=Inbox.EVERYONE.equals(key);List<String> people=Inbox.people(key);String seed=group?g.id:key;int[] c=AVATARS[Math.abs(seed.hashCode()%AVATARS.length)];
        String text=group?initial(g.name):people.size()==1?initial(memberName(g,people.get(0))):"+"+people.size();
        TextView a=new TextView(this);a.setText(text);a.setTextColor(c[1]);a.setTextSize(size>36?16:13);a.setGravity(Gravity.CENTER);a.setTypeface(null,Typeface.BOLD);
        a.setBackground(shape(c[0],group?12:size/2,0));a.setLayoutParams(new LinearLayout.LayoutParams(dp(size),dp(size)));a.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);return a;
    }
    private static String initial(String name){String s=name.trim();return s.isEmpty()?"?":s.substring(0,s.offsetByCodePoints(0,1)).toUpperCase(Locale.ROOT);}
    private String preview(Protocol.Group g,String key,MessageRecord r){
        String who=r.outgoing?"You: ":Inbox.people(key).size()==1?"":memberName(g,r.sender)+": ";
        if(r.kind.equals("once"))return who+"View-once message";
        String text=shownText(g,r);if(text!=null)return who+text.replace('\n',' ');
        return who+(Inbox.preview(r.mime,r.name,0)==Inbox.IMAGE?"Photo · ":"File · ")+r.name;
    }
    /** The readable text of a typed message with its @mentions, or null for files, view-once and long messages. */
    private String shownText(Protocol.Group g,MessageRecord r){String body=typedBody(r);return body==null?null:Inbox.show(body,r.mentions,fp->fp.equals(ownId)?"You":memberName(g,fp)).text;}
    private String typedBody(MessageRecord r){
        if(!r.kind.equals("file")||!Inbox.typed(r.name,r.mime))return null;String cached=texts.get(r.payload);if(cached!=null)return cached;
        try{File f=new File(plainDirectory(),r.payload);if(f.length()>64*1024+28)return null;byte[] b=readPlain(vault,r.payload);try{String s=new String(b,java.nio.charset.StandardCharsets.UTF_8);texts.put(r.payload,s);return s;}finally{Arrays.fill(b,(byte)0);}}
        catch(Exception e){return null;}
    }
    private String shortWhen(long time){
        Calendar now=Calendar.getInstance(),then=Calendar.getInstance();then.setTimeInMillis(time);
        if(now.get(Calendar.YEAR)==then.get(Calendar.YEAR)&&now.get(Calendar.DAY_OF_YEAR)==then.get(Calendar.DAY_OF_YEAR))return DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(time));
        return DateFormat.getDateInstance(DateFormat.SHORT).format(new Date(time));
    }
    private String dayLabel(long time){
        Calendar day=Calendar.getInstance();day.setTimeInMillis(time);Calendar today=Calendar.getInstance();
        if(today.get(Calendar.YEAR)==day.get(Calendar.YEAR)&&today.get(Calendar.DAY_OF_YEAR)==day.get(Calendar.DAY_OF_YEAR))return "Today";
        today.add(Calendar.DAY_OF_YEAR,-1);if(today.get(Calendar.YEAR)==day.get(Calendar.YEAR)&&today.get(Calendar.DAY_OF_YEAR)==day.get(Calendar.DAY_OF_YEAR))return "Yesterday";
        return DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(time));
    }
    private static long dayOf(long time){Calendar c=Calendar.getInstance();c.setTimeInMillis(time);return c.get(Calendar.YEAR)*1000L+c.get(Calendar.DAY_OF_YEAR);}
    private boolean expired(MessageRecord r){Protocol.Group g=group(r.group);long now=System.currentTimeMillis();return g==null||now>=g.expires||(r.expiresAt>0&&now>=r.expiresAt);}
    private String when(long time){return DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(new Date(time));}
    /** Who a message typed in this conversation goes to: every current member, or exactly its people. */
    private List<String> audience(Protocol.Group g,String key){
        List<String> out=new ArrayList<>();
        if(Inbox.EVERYONE.equals(key)){for(String id:g.members.keySet())if(!id.equals(ownId)&&SealedProtocol.member(g,id)!=null)out.add(id);}
        else out.addAll(Inbox.people(key));
        return out;
    }
    /** The chat header's second line: exactly who a message typed here goes to. */
    private String toLine(Protocol.Group g,String key){
        List<String> names=new ArrayList<>();for(String id:audience(g,key))names.add(memberName(g,id));
        String relay=allOnRelay(g,key)?" · on relay":"";
        if(Inbox.EVERYONE.equals(key))return names.isEmpty()?"Group chat · no one else yet":"To everyone ("+names.size()+"): "+String.join(", ",names)+relay;
        return (names.size()==1?"Direct · only ":"Only ")+String.join(", ",names)+" · "+g.name+relay;
    }
    private void recipientsDialog(Protocol.Group g,String key){
        boolean all=Inbox.EVERYONE.equals(key);StringBuilder list=new StringBuilder();
        for(String id:audience(g,key)){list.append("\n• ").append(memberName(g,id));if(onMyRelay(id))list.append(" (on your relay)");}
        String text=all?"Every message you send here is encrypted for each member of "+g.name+":\n"+list+"\n\nNew members get messages sent after they join. To write to only some people, start a direct chat; the others can't open it."
                       :"Only these people can open messages sent here:\n"+list+"\n\nOther members of "+g.name+" can't open them.";
        AlertDialog.Builder b=new AlertDialog.Builder(this).setTitle(all?"Who gets these":"Who gets these").setMessage(text).setNegativeButton("Close",null);
        if(all)b.setPositiveButton("Message someone privately",(d,w)->{selected=g;chatPicks.clear();page="new-chat";render();});
        else b.setPositiveButton("Open the group chat",(d,w)->openChat(g,Inbox.EVERYONE));
        transientDialog=b.show();
    }
    private void chat(){
        Protocol.Group g=group(chatGroup);if(g==null||chatKey==null||chatKey.isEmpty()){page="messages";messages();return;}String key=chatKey;
        nav.setVisibility(View.GONE);chatBar.setVisibility(View.VISIBLE);
        Button back=iconButton("←","Back to chats",()->{page="messages";render();});chatBar.addView(back);
        chatBar.addView(avatar(g,key,34));
        LinearLayout who=column();who.setPadding(dp(10),0,0,0);TextView name=tight(label(chatName(g,key),17,WHITE));name.setSingleLine(true);name.setEllipsize(android.text.TextUtils.TruncateAt.END);who.addView(name);
        TextView to=tight(label(toLine(g,key),11,MUTED));to.setSingleLine(true);to.setEllipsize(android.text.TextUtils.TruncateAt.END);who.addView(to);
        who.setClickable(true);who.setContentDescription(chatName(g,key)+". "+toLine(g,key)+". Tap to see who gets these messages.");who.setOnClickListener(v->recipientsDialog(g,key));
        chatBar.addView(who,new LinearLayout.LayoutParams(0,-2,1));
        chatBar.addView(iconButton(ttlMillis>0||viewOnce?"⏱•":"⏱","Disappearing and view-once options",this::messageOptions));
        List<MessageRecord> items=Inbox.thread(vault.history,g.id,key,ownId);
        if(items.isEmpty()){TextView hint=label(Inbox.EVERYONE.equals(key)?"Messages here go to everyone in "+g.name+".":"Messages here go only to "+chatName(g,key)+".",13,MUTED);hint.setGravity(Gravity.CENTER);body.addView(hint);}
        long day=-1;for(MessageRecord r:items){long d=dayOf(r.createdAt);if(d!=day){day=d;TextView sep=label(dayLabel(r.createdAt),11,MUTED);sep.setGravity(Gravity.CENTER);sep.setPadding(dp(10),dp(2),dp(10),dp(2));sep.setBackground(shape(CARD,8,0));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,-2);p.gravity=Gravity.CENTER_HORIZONTAL;p.setMargins(0,dp(10),0,dp(4));body.addView(sep,p);}body.addView(bubble(g,key,r));}
        List<String> gone=new ArrayList<>();for(String id:Inbox.people(key))if(SealedProtocol.member(g,id)==null)gone.add(memberName(g,id));
        if(!gone.isEmpty()){note(String.join(", ",gone)+(gone.size()==1?" is":" are")+" no longer in "+g.name+". You can read this chat but not send to it.");return;}
        if(audience(g,key).isEmpty()){note("No one else is in "+g.name+" yet. Invite someone from Groups first.");return;}
        composer(g,key);
    }
    private View bubble(Protocol.Group g,String key,MessageRecord r){
        boolean mine=r.outgoing,mentioned=!mine&&Inbox.mentions(r,ownId);
        LinearLayout b=column();b.setPadding(dp(12),dp(7),dp(12),dp(6));
        GradientDrawable bg=shape(mine?0xff12372f:CARD,18,mine?0:(mentioned?GREEN:LINE));float big=dp(18),small=dp(5);bg.setCornerRadii(mine?new float[]{big,big,big,big,small,small,big,big}:new float[]{big,big,big,big,big,big,small,small});b.setBackground(bg);
        if(!mine&&Inbox.people(key).size()!=1){int[] c=AVATARS[Math.abs(r.sender.hashCode()%AVATARS.length)];b.addView(tight(label(memberName(g,r.sender),12,c[1])));}
        String body=r.kind.equals("once")?null:typedBody(r);
        if(r.kind.equals("once"))b.addView(tight(label("👁 View-once message",15,WHITE)));
        else if(body!=null){
            Inbox.Shown shown=Inbox.show(body,r.mentions,fp->fp.equals(ownId)?"You":memberName(g,fp));android.text.SpannableString s=new android.text.SpannableString(shown.text);
            for(int[] range:shown.ranges){s.setSpan(new android.text.style.ForegroundColorSpan(GREEN),range[0],range[1],android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);s.setSpan(new android.text.style.BackgroundColorSpan(0xff0b4a3d),range[0],range[1],android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);}
            TextView text=tight(label("",16,WHITE));text.setText(s);b.addView(text);
        }else if(Inbox.preview(r.mime,r.name,0)==Inbox.IMAGE&&!expired(r)){
            ImageView image=new ImageView(this);image.setTag(r.payload);image.setScaleType(ImageView.ScaleType.CENTER_CROP);image.setBackground(shape(0xff0b2a23,12,0));image.setClipToOutline(true);image.setContentDescription("Photo "+r.name);
            b.addView(image,new LinearLayout.LayoutParams(dp(220),dp(165)));thumbnail(image,r);b.addView(tight(label(r.name,12,MUTED)));
        }else{LinearLayout file=new LinearLayout(this);file.setGravity(Gravity.CENTER_VERTICAL);file.setPadding(dp(8),dp(8),dp(10),dp(8));file.setBackground(shape(mine?0xff0b2a23:BG,12,0));
            file.addView(tight(label("📄",20,GREEN)));TextView fn=tight(label(Inbox.typed(r.name,r.mime)?"Long message · tap to read":r.name,15,WHITE));fn.setPadding(dp(8),0,0,0);file.addView(fn);b.addView(file);}
        StringBuilder meta=new StringBuilder(DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(r.createdAt)));
        if(r.expiresAt>0)meta.insert(0,"⏱ ");
        if(mine)meta.append("  ").append(statusMark(r));else if(!r.route.isEmpty())meta.append("  via ").append(viaWord(r.route));
        if(r.reduced)meta.append("  ⚠");
        TextView m=tight(label(meta.toString(),11,MUTED));m.setGravity(Gravity.END);b.addView(m,new LinearLayout.LayoutParams(-1,-2));
        if(expired(r))b.setAlpha(.5f);else{b.setClickable(true);b.setOnClickListener(v->{if(mine&&!r.confirmed){if(r.route.equals(MessageRecord.ROUTE_RELAY))relayRetry(r);else confirmSent(r,null,null);}else openHistory(r);});if(mine)b.setOnLongClickListener(v->{messageActions(r);return true;});}
        b.setContentDescription((mine?"You":memberName(g,r.sender))+": "+(body!=null?shownText(g,r):r.kind.equals("once")?"view-once message":r.name)+(mine?", "+statusWords(r):r.route.isEmpty()?"":", via "+viaWord(r.route)));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,-2);p.gravity=mine?Gravity.END:Gravity.START;p.setMargins(mine?dp(56):0,dp(3),mine?0:dp(56),dp(3));b.setLayoutParams(p);b.setMinimumWidth(dp(96));return b;
    }
    /**
     * Honest status. Relay (2.1.0): ✓ once the relay has it, ✓✓ when each recipient's phone sent back an
     * encrypted receipt. Other routes: Enigma can't see past a hand-over to another app.
     */
    private static String statusMark(MessageRecord r){
        if(r.route.equals(MessageRecord.ROUTE_RELAY)){if(!r.confirmed)return "relay · not sent, tap to retry";if(r.delivered.size()>=r.to.size())return "✓✓ delivered";if(!r.delivered.isEmpty())return "✓✓ "+r.delivered.size()+"/"+r.to.size();return "✓ relay";}
        return routeMark(r.route)+(r.confirmed?"":" · not confirmed");
    }
    private static String statusWords(MessageRecord r){
        if(r.route.equals(MessageRecord.ROUTE_RELAY)){if(!r.confirmed)return "not sent by relay yet";if(r.delivered.size()>=r.to.size())return "delivered by relay";if(!r.delivered.isEmpty())return "delivered to "+r.delivered.size()+" of "+r.to.size();return "sent by relay";}
        return routeWords(r.route)+(r.confirmed?"":", not confirmed");
    }
    private static String viaWord(String route){switch(route){case MessageRecord.ROUTE_RELAY:return "relay";case MessageRecord.ROUTE_SIGNAL:return "Signal";case MessageRecord.ROUTE_EMAIL:return "email";case MessageRecord.ROUTE_TEXT:return "pasted text";case MessageRecord.ROUTE_SHARE:return "shared";default:return "file";}}
    private static String routeMark(String route){
        switch(route){case MessageRecord.ROUTE_SIGNAL:return "↗ Signal";case MessageRecord.ROUTE_EMAIL:return "↗ email";case MessageRecord.ROUTE_TEXT:return "↗ text";default:return "↗ shared";}
    }
    private static String routeWords(String route){
        switch(route){case MessageRecord.ROUTE_SIGNAL:return "handed to Signal";case MessageRecord.ROUTE_EMAIL:return "handed to email";case MessageRecord.ROUTE_TEXT:return "shared as text";default:return "shared to another app";}
    }
    private void thumbnail(ImageView view,MessageRecord r){
        Bitmap cached=thumbs.get(r.payload);if(cached!=null){view.setImageBitmap(cached);return;}
        Vault v=vault;int generation=session;String name=r.payload;
        thumbWorker.execute(()->{Bitmap made=null;try{byte[] content=readPlain(v,name);try{made=decodeThumb(content);}finally{Arrays.fill(content,(byte)0);}}catch(Exception ignored){}
            Bitmap result=made;if(result==null)return;
            ui.post(()->{if(generation!=session||vault!=v||isDestroyed()){result.recycle();return;}thumbs.put(name,result);if(name.equals(view.getTag()))view.setImageBitmap(result);});});
    }
    private static Bitmap decodeThumb(byte[] content){
        BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(content,0,content.length,bounds);if(bounds.outWidth<=0||bounds.outHeight<=0)return null;
        int sample=1;while(Math.max(bounds.outWidth,bounds.outHeight)/sample>640)sample*=2;BitmapFactory.Options o=new BitmapFactory.Options();o.inSampleSize=sample;return BitmapFactory.decodeByteArray(content,0,content.length,o);
    }
    private void composer(Protocol.Group g,String key){
        composer.setVisibility(View.VISIBLE);
        if(sendUri!=null){LinearLayout chip=new LinearLayout(this);chip.setGravity(Gravity.CENTER_VERTICAL);TextView n=tight(label("📎 "+sendName,14,WHITE));n.setSingleLine(true);n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);chip.addView(n,new LinearLayout.LayoutParams(0,-2,1));chip.addView(pill("Remove",()->{sendUri=null;sendName=null;dropCameraFiles();render();}));composer.addView(chip);}
        if(ttlMillis>0||viewOnce)composer.addView(tight(label(optionsText(),12,GREEN)));
        MessageRecord last=undoRecord==null?null:current(undoRecord);
        if(last!=null&&last.group.equals(g.id)&&Inbox.key(last,ownId).equals(key)){
            LinearLayout bar=new LinearLayout(this);bar.setGravity(Gravity.CENTER_VERTICAL);bar.setPadding(dp(12),dp(2),dp(2),dp(2));bar.setBackground(shape(CARD,12,LINE));
            TextView t=tight(label("Handed to "+appName(last.route)+". Didn't go?",13,WHITE));bar.addView(t,new LinearLayout.LayoutParams(0,-2,1));
            android.text.SpannableStringBuilder typed=undoDraft;
            Button undo=pill("Undo",()->{undoRecord=null;undoDraft=null;removeMessage(last,typed);});undo.setContentDescription("Undo: remove the message and put the text back");bar.addView(undo);
            bar.addView(iconButton("✕","Hide, it was sent",()->{undoRecord=null;undoDraft=null;render();}));
            LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-1,-2);bp.setMargins(0,0,0,dp(6));composer.addView(bar,bp);
        }
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.BOTTOM);
        row.addView(iconButton("+","Attach a file or photo",()->pickFile("attach")));row.addView(iconButton("📷","Take a photo",this::takePhoto));
        EditText e=editor(Inbox.EVERYONE.equals(key)?"Message everyone":"Message "+chatName(g,key),true);e.setGravity(Gravity.CENTER_VERTICAL);e.setMaxLines(5);e.setPadding(dp(14),dp(10),dp(14),dp(10));e.setBackground(shape(CARD,22,LINE));e.setText(draft);e.setSelection(e.length());e.setContentDescription("Message to "+chatName(g,key));
        boolean mentionable=audience(g,key).size()>1;
        e.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence t,int a,int b,int c){}
            public void onTextChanged(CharSequence t,int start,int before,int count){if(mentionable&&count==1&&before==0&&t.charAt(start)=='@')ui.post(()->pickMention(g,key,e,start));}
            public void afterTextChanged(android.text.Editable s){draft=new android.text.SpannableStringBuilder(s);}});
        LinearLayout.LayoutParams ep=new LinearLayout.LayoutParams(0,-2,1);ep.setMargins(dp(6),0,dp(6),0);row.addView(e,ep);message=e;
        Button send=iconButton("➤","Send",()->sendMessage(null));send.setTextColor(BG);send.setBackground(shape(GREEN,22,0));
        send.setOnLongClickListener(v->{routeDialog("Send this message by",effectiveRoute(g,key),true,false,false,sendUri==null,(route,chat,asDefault)->{applyRoute(g,key,route,chat,asDefault);sendMessage(route);});return true;});row.addView(send);
        composer.addView(row);
        String way=effectiveRoute(g,key);
        Button chip=pill(way==null?"Send by: choose ▾":"Send by: "+routeTitle(way)+routeReason(g,key,way)+" ▾",()->chatRoutePicker(g,key));chip.setTextSize(12);chip.setContentDescription(way==null?"Choose how this chat sends":"This chat sends by "+routeTitle(way)+". Tap to change.");
        LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-2,dp(34));cp.gravity=Gravity.CENTER_HORIZONTAL;cp.setMargins(0,dp(4),0,0);composer.addView(chip,cp);
    }
    /**
     * This chat's own route; else the relay when everyone in the chat is on this phone's relay (2.1.0);
     * else the way the latest message in this chat arrived (2.1.0); else the default from Device
     * settings; else none (ask). Routes no longer available are skipped.
     */
    private String effectiveRoute(Protocol.Group g,String key){
        String own=vault.routes.get(g.id+"\n"+key);if(validRoute(own))return own;
        if(allOnRelay(g,key))return MessageRecord.ROUTE_RELAY;
        String back=replyRoute(g,key);if(back!=null)return back;
        return validRoute(vault.defaultRoute)?vault.defaultRoute:null;
    }
    /** Why a chat without its own choice uses its route, for the Send by button. */
    private String routeReason(Protocol.Group g,String key,String way){
        if(validRoute(vault.routes.get(g.id+"\n"+key)))return "";
        if(way.equals(MessageRecord.ROUTE_RELAY)&&allOnRelay(g,key))return " (all on relay)";
        if(way.equals(replyRoute(g,key)))return " (how they wrote)";
        return " (default)";
    }
    private boolean validRoute(String r){
        if(r==null||r.isEmpty())return false;
        if(r.equals(MessageRecord.ROUTE_SIGNAL))return signalInstalled();if(r.equals(MessageRecord.ROUTE_EMAIL))return emailAvailable();if(r.equals(MessageRecord.ROUTE_RELAY))return relayReady();
        return r.equals(MessageRecord.ROUTE_SHARE)||r.equals(MessageRecord.ROUTE_TEXT);
    }
    private static String routeTitle(String route){switch(route){case MessageRecord.ROUTE_RELAY:return "Relay";case MessageRecord.ROUTE_SIGNAL:return "Signal";case MessageRecord.ROUTE_EMAIL:return "Email";case MessageRecord.ROUTE_TEXT:return "Copy as text";default:return "Other app";}}
    /** route null = ask each time. */
    private void applyRoute(Protocol.Group g,String key,String route,boolean forChat,boolean asDefault){
        if(asDefault){vault.defaultRoute=route==null?"":route;vault.routes.remove(g.id+"\n"+key);return;}
        if(forChat){if(route==null)vault.routes.remove(g.id+"\n"+key);else vault.routes.put(g.id+"\n"+key,route);}
    }
    private void chatRoutePicker(Protocol.Group g,String key){
        routeDialog("How "+chatName(g,key)+" sends",effectiveRoute(g,key),false,true,true,true,(route,chat,asDefault)->work(()->{applyRoute(g,key,route,true,asDefault);persist();return true;},ok->render()));
    }
    private void defaultRoutePicker(){
        routeDialog("Default way to send",validRoute(vault.defaultRoute)?vault.defaultRoute:null,false,false,true,true,(route,chat,asDefault)->work(()->{vault.defaultRoute=route==null?"":route;persist();return true;},ok->render()));
    }
    private String optionsText(){String s=ttlMillis>0?"Disappears "+ttlLabel(ttlMillis)+" after sending":"";if(viewOnce)s+=(s.isEmpty()?"":" · ")+"View once";return s;}
    private static final long[] TTL_VALUES={0,300000,3600000,86400000,604800000,2592000000L};
    private static final String[] TTL_LABELS={"Off","5 minutes","1 hour","24 hours","7 days","30 days"};
    private static String ttlLabel(long ttl){for(int i=0;i<TTL_VALUES.length;i++)if(TTL_VALUES[i]==ttl)return TTL_LABELS[i];return "later";}
    private void messageOptions(){
        LinearLayout view=column();view.setPadding(dp(20),dp(4),dp(20),0);view.addView(label("DISAPPEARING MESSAGES",10,GREEN));
        Spinner ttl=new Spinner(this);ttl.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,TTL_LABELS));int current=0;for(int i=0;i<TTL_VALUES.length;i++)if(TTL_VALUES[i]==ttlMillis)current=i;ttl.setSelection(current);view.addView(ttl);
        view.addView(label("Expiry stops Enigma opening the message after that time. It can't erase a copy someone already saved.",13,MUTED));
        CheckBox once=new CheckBox(this);once.setText("View once: not kept after it is read");once.setChecked(viewOnce);view.addView(once);
        transientDialog=new AlertDialog.Builder(this).setTitle("Message options").setView(view).setNegativeButton("Cancel",null).setPositiveButton("Done",(d,w)->{ttlMillis=TTL_VALUES[ttl.getSelectedItemPosition()];viewOnce=once.isChecked();render();}).show();
    }
    private void pickMention(Protocol.Group g,String key,EditText e,int at){
        if(message!=e)return;ArrayList<String[]> options=new ArrayList<>();ArrayList<Runnable> actions=new ArrayList<>();
        for(String id:audience(g,key)){String name=memberName(g,id);options.add(new String[]{name,""});actions.add(()->{
            android.text.Editable ed=e.getText();if(at>=ed.length()||ed.charAt(at)!='@')return;String label="@"+name;
            ed.replace(at,at+1,label+" ");ed.setSpan(new android.text.Annotation("mention",id),at,at+label.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ed.setSpan(new android.text.style.ForegroundColorSpan(GREEN),at,at+label.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);e.setSelection(Math.min(ed.length(),at+label.length()+1));e.requestFocus();});}
        choices("Mention",options,actions);
    }
    /** How a sealed message travels: the owner's relay (2.1.0), or handed to another app. */
    private boolean signalInstalled(){try{getPackageManager().getPackageInfo(SIGNAL,0);return true;}catch(Exception e){return false;}}
    private boolean emailAvailable(){return !getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_SENDTO,Uri.parse("mailto:")),0).isEmpty();}
    private interface RouteChoice{void run(String route,boolean forChat,boolean asDefault);}
    /**
     * Pick a route. {@code chatBox}: offer "Use for this chat from now on"; {@code defaultBox}: offer
     * "Make it my default for all chats" (always shown when picking for a chat or the default);
     * {@code askRow}: offer "Ask each time" (route null). The current choice is ticked.
     */
    private void routeDialog(String heading,String current,boolean chatBox,boolean picking,boolean askRow,boolean allowText,RouteChoice choice){
        ScrollView scroll=new ScrollView(this);LinearLayout list=column();list.setPadding(dp(20),dp(4),dp(20),dp(4));scroll.addView(list);
        CheckBox forChat=new CheckBox(this);forChat.setText("Use for this chat from now on");forChat.setChecked(current==null);
        CheckBox asDefault=new CheckBox(this);asDefault.setText("Make it my default for all chats");
        boolean deviceDefault=!picking&&!chatBox;
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(heading).setView(scroll).setNegativeButton("Cancel",null).create();
        RelayLink rl=savedRelay(),backup=relays()[1];
        String[][] routes={{MessageRecord.ROUTE_RELAY,"Relay","Through your own relay"+(rl==null?"":" at "+rl.address())+(backup==null?"":", or your backup at "+backup.address()+" if it doesn't answer")+", with delivered ticks. Only people on your relays get it."},{MessageRecord.ROUTE_SIGNAL,"Signal","Opens Signal with the .enigma file; you pick the chat there."},{MessageRecord.ROUTE_EMAIL,"Email","Attaches the .enigma file to a new email."},{MessageRecord.ROUTE_SHARE,"Other app","Android's share sheet: WhatsApp, Files, USB and more."},{MessageRecord.ROUTE_TEXT,"Copy as text","A block of text to paste into any chat. Not for files."}};
        for(String[] r:routes){
            if(!validRoute(r[0]))continue;if(r[0].equals(MessageRecord.ROUTE_TEXT)&&!allowText)continue;
            Runnable chosen=()->{dialog.dismiss();choice.run(r[0],chatBox&&forChat.isChecked(),asDefault.isChecked());};
            boolean on=r[0].equals(current);list.addView(on?primary("✓ "+r[1],chosen):button(r[1],chosen));list.addView(label(r[2],12,MUTED));
        }
        if(askRow){Runnable chosen=()->{dialog.dismiss();choice.run(null,chatBox&&forChat.isChecked(),asDefault.isChecked());};list.addView(current==null?primary("✓ Ask each time",chosen):button("Ask each time",chosen));}
        if(chatBox)list.addView(forChat);if(!deviceDefault)list.addView(asDefault);
        list.addView(label("Enigma can't see inside other apps. When you come back, Undo takes the message back if it didn't go. Messages sent by relay show ✓ when the relay has them and ✓✓ when they arrive.",12,MUTED));
        transientDialog=dialog;dialog.show();
    }
    private void sendMessage(String chosen){
        Protocol.Group g=group(chatGroup);String key=chatKey;if(g==null||key==null)return;
        String route=chosen!=null?chosen:effectiveRoute(g,key);
        if(route==null||!validRoute(route)){routeDialog("Send this message by",null,true,false,false,sendUri==null,(r,chat,asDefault)->{applyRoute(g,key,r,chat,asDefault);sendMessage(r);});return;}
        if(route.equals(MessageRecord.ROUTE_TEXT)&&sendUri!=null){routeDialog("Files can't go as text. Send this file by",null,false,false,false,false,(r,chat,asDefault)->{applyRoute(g,key,r,chat,asDefault);sendMessage(r);});return;}
        android.text.Editable typed=message==null?null:message.getText();String text=typed==null?"":typed.toString();
        if(sendUri==null&&text.trim().isEmpty()){error("Type a message or attach a file first.");return;}
        List<int[]> ranges=new ArrayList<>();List<String> mentioned=new ArrayList<>();
        if(typed!=null&&sendUri==null){android.text.Annotation[] spans=typed.getSpans(0,typed.length(),android.text.Annotation.class);Arrays.sort(spans,(a,b)->Integer.compare(typed.getSpanStart(a),typed.getSpanStart(b)));int last=-1;
            for(android.text.Annotation a:spans){if(!"mention".equals(a.getKey()))continue;int s=typed.getSpanStart(a),en=typed.getSpanEnd(a);String id=a.getValue();
                if(s<=last||en<=s||!text.substring(s,en).equals("@"+memberName(g,id))||!audience(g,key).contains(id))continue;ranges.add(new int[]{s,en});mentioned.add(id);last=en;}}
        String body=sendUri==null?Inbox.encode(text,ranges):"";
        sealAndSend(g,key,route,body,mentioned);
    }
    /**
     * 2.4.0: take a photo now and attach it. The phone's camera app writes the picture straight into
     * Enigma's private cache (cache/camera, shared only with that app for this one capture); Enigma
     * encrypts it like any attachment and deletes the plain picture once it is sent, removed, when
     * the chat changes, on lock, and at every unlock.
     */
    private void takePhoto(){
        if(checkSelfPermission(android.Manifest.permission.CAMERA)!=android.content.pm.PackageManager.PERMISSION_GRANTED){beginHandoff();cameraPermission.launch(android.Manifest.permission.CAMERA);return;}
        takePhotoNow();
    }
    private void takePhotoNow(){
        try{
            dropCameraFiles();File dir=new File(getCacheDir(),"camera");if(!dir.exists()&&!dir.mkdirs())throw new IOException("Could not prepare the camera");
            String stamp=new java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss",Locale.ROOT).format(new Date());cameraFile=new File(dir,"Photo "+stamp+".jpg");if(!cameraFile.createNewFile())cameraFile=File.createTempFile("Photo "+stamp+" ",".jpg",dir);Uri uri=FileProvider.getUriForFile(this,getPackageName()+".files",cameraFile);
            beginHandoff();takePicture.launch(uri);
        }catch(ActivityNotFoundException e){handoff=false;dropCameraFiles();error("No camera app is available. Attach a photo with + instead.");}
        catch(Exception e){handoff=false;dropCameraFiles();error(e.getMessage()==null?"The camera could not be opened":e.getMessage());}
    }
    private void tookPhoto(boolean ok){
        File f=cameraFile;
        if(!ok||f==null||!f.isFile()||f.length()==0||vault==null){dropCameraFiles();return;}
        if(group(chatGroup)==null||chatKey==null){dropCameraFiles();return;}
        attach(FileProvider.getUriForFile(this,getPackageName()+".files",f));
    }
    /** Deletes plain photos taken for a message (they are encrypted before sending). */
    private void dropCameraFiles(){cameraFile=null;File[] files=new File(getCacheDir(),"camera").listFiles();if(files!=null)for(File f:files)f.delete();}
    private void attach(Uri uri){
        work(()->{String name="file";try(Cursor cursor=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
                if(cursor!=null && cursor.moveToFirst()){int n=cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME),s=cursor.getColumnIndex(OpenableColumns.SIZE);if(n>=0&&cursor.getString(n)!=null)name=cursor.getString(n);if(s>=0 && !cursor.isNull(s) && cursor.getLong(s)>SealedProtocol.MAX_CONTENT)throw new IOException("Files must be 50 MB or smaller");}}
            return name;},name->{sendUri=uri;sendName=name;page=group(chatGroup)!=null&&chatKey!=null?"chat":"messages";render();});
    }
    /**
     * One package for everyone in the conversation: each recipient gets the content key wrapped under
     * one of their one-time keys (or their backup key when none are left: "reduced protection"). The
     * signed package also says whether it went to everyone and who is @mentioned. One history record
     * per message; the readable copy is kept encrypted in the vault unless View once is chosen.
     */
    private void sealAndSend(Protocol.Group g,String key,String route,String typed,List<String> mentions){
        List<String> to=audience(g,key);boolean everyone=Inbox.EVERYONE.equals(key);String name=sendName;long ttl=ttlMillis;boolean once=viewOnce;Uri uri=sendUri;
        work(()->{
            byte[] content;String fileName=Inbox.TEXT_NAME,mime=Inbox.TEXT_MIME;
            if(uri==null)content=typed.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            else{try(InputStream in=getContentResolver().openInputStream(uri)){if(in==null)throw new IOException("Could not open that file");ByteArrayOutputStream b=new ByteArrayOutputStream();copy(in,b,SealedProtocol.MAX_CONTENT);content=b.toByteArray();}
                fileName=name;mime=getContentResolver().getType(uri);if(mime==null)mime="application/octet-stream";}
            try{
                long now=System.currentTimeMillis();List<String> reduced=new ArrayList<>();
                byte[] packet=seal(g,to,new SealedProtocol.Content(fileName,mime,content,ttl,once,everyone,mentions),reduced);
                String id=SealedProtocol.idOf(packet),packetName=id+".enigma";
                try(FileOutputStream out=new FileOutputStream(new File(historyDirectory(),packetName))){out.write(packet);out.getFD().sync();}
                String plain=once?"":storePlain(content);long expires=ttl<=0?0:now+ttl;
                if(uri==null&&!once)texts.put(plain,typed);
                MessageRecord record=new MessageRecord(id,g.id,ownId,to,once?"once":"file",plain,fileName,mime,packetName,now,expires,true,!reduced.isEmpty(),everyone,mentions,route,false);remember(record);
                Object share;if(MessageRecord.ROUTE_RELAY.equals(route))share=Boolean.TRUE;else if(MessageRecord.ROUTE_TEXT.equals(route))share=SealedProtocol.toText(packet);else{File cached=cacheFile();try(FileOutputStream out=new FileOutputStream(cached)){out.write(packet);}share=cached;}
                return new Object[]{share,reduced,record};
            }finally{Arrays.fill(content,(byte)0);}
        },value->{
            android.text.SpannableStringBuilder typedDraft=uri==null&&message!=null?new android.text.SpannableStringBuilder(message.getText()):null;
            sendUri=null;sendName=null;dropCameraFiles();draft=new android.text.SpannableStringBuilder();viewOnce=false;if(message!=null)message.setText("");page="chat";render();
            @SuppressWarnings("unchecked") List<String> reduced=(List<String>)value[1];
            if(!reduced.isEmpty())Toast.makeText(this,"Reduced protection for "+String.join(", ",reduced)+": no one-time keys left. They refill when that person messages you.",Toast.LENGTH_LONG).show();
            dispatch(route,value[0],chatName(g,key),(MessageRecord)value[2],typedDraft);
        });
    }
    /** Worker. Seals content for these members of the group, taking one of each one's one-time keys (or noting reduced protection). */
    private byte[] seal(Protocol.Group g,List<String> to,SealedProtocol.Content content,List<String> reduced)throws Exception{
        if(to.isEmpty())throw new SecurityException("No one else is in this group yet");
        long now=System.currentTimeMillis();List<SealedProtocol.Recipient> list=new ArrayList<>();
        for(String id:to){
            Identity.Public pub=SealedProtocol.member(g,id);if(pub==null||id.equals(ownId))throw new SecurityException(memberName(g,id)+" is no longer in this group");
            PreKey backup=vault.pools.theirBackup(id);if(backup==null)throw new SecurityException(memberName(g,id)+"'s keys are missing on this phone. Ask the group owner to send a group update.");
            PreKey oneTime=vault.pools.take(id);if(oneTime==null)reduced.add(memberName(g,id));
            list.add(new SealedProtocol.Recipient(pub,backup,oneTime,vault.pools.issue(vault.identity,entropy,id,KeyPools.REFILL,now)));
        }
        return SealedProtocol.seal(g,vault.identity,vault.pools.backup(vault.identity,entropy,now),list,content,JoinProtocol.carrier(g),entropy);
    }
    /**
     * Hands the sealed package to the chosen app. Enigma stays unlocked for up to two minutes while
     * the owner is there (screen lock or the time running out still locks it). When they come back,
     * an unconfirmed message asks "Did it send?" ({@link #afterHandover}).
     */
    private void dispatch(String route,Object share,String who,MessageRecord record,android.text.SpannableStringBuilder typed){
        if(MessageRecord.ROUTE_RELAY.equals(route)){if(record!=null)sendByRelay(record,typed);return;}
        Intent go;
        if(share instanceof String)go=Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,(String)share),"Send encrypted text to "+who);
        else{
            File file=(File)share;Uri uri=FileProvider.getUriForFile(this,getPackageName()+".files",file);
            Intent send=new Intent(Intent.ACTION_SEND).setType("application/octet-stream").putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);send.setClipData(ClipData.newRawUri("Enigma encrypted file",uri));
            if(MessageRecord.ROUTE_SIGNAL.equals(route)&&signalInstalled())go=new Intent(send).setPackage(SIGNAL);
            else if(MessageRecord.ROUTE_EMAIL.equals(route))go=emailIntent(send,who);
            else go=Intent.createChooser(send,"Send encrypted file to "+who);
        }
        undoRecord=null;undoDraft=null;pendingHandover=record==null||record.confirmed?null:record;pendingDraft=typed;handingOver=true;beginHandoff(HANDOVER);
        try{startActivity(go);}catch(ActivityNotFoundException e){handoff=false;handingOver=false;MessageRecord waiting=pendingHandover;pendingHandover=null;android.text.SpannableStringBuilder back=pendingDraft;pendingDraft=null;
            if(waiting!=null)confirmSent(waiting,back,"That app isn't available. Remove the message and choose another way?");}
    }
    /**
     * 2.0.2: an ACTION_SEND aimed at each installed mail app (found through mailto:). 2.0.1 wrapped a
     * mailto: selector in a chooser, which some mail apps and Android versions open without the file
     * or refuse. One mail app opens directly; several are offered in a chooser.
     */
    private Intent emailIntent(Intent send,String who){
        android.content.pm.PackageManager pm=getPackageManager();LinkedHashSet<String> apps=new LinkedHashSet<>();
        for(android.content.pm.ResolveInfo ri:pm.queryIntentActivities(new Intent(Intent.ACTION_SENDTO,Uri.parse("mailto:")),0))apps.add(ri.activityInfo.packageName);
        List<Intent> targeted=new ArrayList<>();
        for(String app:apps){Intent t=new Intent(send).setPackage(app).putExtra(Intent.EXTRA_SUBJECT,"Enigma message").putExtra(Intent.EXTRA_TEXT,"Encrypted with Enigma. Open the attached .enigma file with Enigma.");if(!pm.queryIntentActivities(t,0).isEmpty())targeted.add(t);}
        if(targeted.isEmpty())return Intent.createChooser(send,"Email encrypted file to "+who);
        if(targeted.size()==1)return targeted.get(0);
        Intent chooser=Intent.createChooser(targeted.remove(0),"Email encrypted file to "+who);chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS,targeted.toArray(new Parcelable[0]));return chooser;
    }
    private static String appName(String route){return MessageRecord.ROUTE_SIGNAL.equals(route)?"Signal":MessageRecord.ROUTE_EMAIL.equals(route)?"your email app":"the other app";}
    private MessageRecord current(MessageRecord r){if(vault==null)return null;for(MessageRecord x:vault.history)if(x.id.equals(r.id)&&x.group.equals(r.group))return x;return null;}
    /**
     * Back from Signal, email or another app (2.0.2): no question. The message counts as handed over
     * and an Undo bar above the composer takes it back (restoring the text) if it didn't go. If Enigma
     * locked first (screen off or two minutes), it stays "not confirmed" and tapping it asks.
     */
    private void afterHandover(){
        MessageRecord r=pendingHandover;android.text.SpannableStringBuilder typed=pendingDraft;pendingHandover=null;pendingDraft=null;
        if(r==null||vault==null||busy)return;MessageRecord now=current(r);if(now==null||now.confirmed)return;
        work(()->{MessageRecord x=current(r);if(x==null)return false;vault.history.set(vault.history.indexOf(x),x.with(x.route,true));persist();return true;},ok->{if(ok){undoRecord=r;undoDraft=typed;}render();});
    }
    private void confirmSent(MessageRecord r,android.text.SpannableStringBuilder typed,String question){
        Protocol.Group g=group(r.group);String who=g==null?"them":chatName(g,Inbox.key(r,ownId));String app=appName(r.route);
        String text=question!=null?question:"Enigma can't see inside "+app+". Did the message go to "+who+"?";
        text+="\n\nNo removes it from this chat"+(typed!=null&&typed.length()>0?" and puts your text back so you can send it another way.":".");
        transientDialog=new AlertDialog.Builder(this).setTitle("Did it send?").setMessage(text)
            .setPositiveButton("Yes, it went",(d,w)->work(()->{MessageRecord x=current(r);if(x!=null){vault.history.set(vault.history.indexOf(x),x.with(x.route,true));persist();}return true;},ok->render()))
            .setNegativeButton("No, remove it",(d,w)->removeMessage(r,typed))
            .setNeutralButton("Not sure",null).show();
    }
    /** Removes a message from this phone only; anyone who already got it keeps it. */
    private void removeMessage(MessageRecord r,android.text.SpannableStringBuilder typed){
        work(()->{vault.history.removeIf(x->x.id.equals(r.id)&&x.group.equals(r.group));persist();cleanupHistory(vault);texts.remove(r.payload);Bitmap t=thumbs.remove(r.payload);if(t!=null)t.recycle();return true;},
            ok->{Protocol.Group g=group(r.group);if(typed!=null&&typed.length()>0&&g!=null&&r.group.equals(chatGroup)&&Inbox.key(r,ownId).equals(chatKey))draft=typed;render();});
    }
    private void messageActions(MessageRecord r){
        ArrayList<String[]> options=new ArrayList<>();ArrayList<Runnable> actions=new ArrayList<>();
        if(!r.confirmed){options.add(new String[]{"It was sent","Marks it as handed over."});actions.add(()->work(()->{MessageRecord x=current(r);if(x!=null){vault.history.set(vault.history.indexOf(x),x.with(x.route,true));persist();}return true;},ok->render()));}
        options.add(new String[]{"Send again another way","The same package; the other phone shows it once."});actions.add(()->shareHistory(r));
        options.add(new String[]{"Delete from this phone","Anyone who already got it keeps their copy."});actions.add(()->transientDialog=new AlertDialog.Builder(this).setTitle("Delete this message?").setMessage("It is removed from this phone only. Anyone who already got it keeps it.").setNegativeButton("Keep",null).setPositiveButton("Delete",(d,w)->removeMessage(r,null)).show());
        choices("Message",options,actions);
    }
    private void receive(){
        body.addView(button("Back to chats",()->{page="messages";render();}));title("Open received");
        note("Open the .enigma file you were sent. Enigma finds the group, checks who sent it and puts it in the right chat.");
        body.addView(primary("Open .enigma file",()->pickFile("decrypt")));
        note("Quicker: tap the .enigma file in Signal, WhatsApp, email or Files and choose Enigma.");
        body.addView(label("GOT A BLOCK OF TEXT INSTEAD?",10,GREEN));
        message=editor("Paste the encrypted text (ENG6:…) here",true);body.addView(message,new LinearLayout.LayoutParams(-1,dp(110)));
        EditText pasted=message;body.addView(button("Open pasted text",()->openPasted(pasted.getText().toString())));
    }
    private void openPasted(String text){
        if(Packets.clean(text).isEmpty()){error("Paste the encrypted text first.");return;}
        work(()->openPacket(SealedProtocol.fromText(text),MessageRecord.ROUTE_TEXT),value->{if(message!=null)message.setText("");afterOpened(value);});
    }
    private void receiveFile(Uri uri,String route){
        work(()->{try(InputStream in=getContentResolver().openInputStream(uri)){if(in==null)throw new IOException("Could not open that file");ByteArrayOutputStream b=new ByteArrayOutputStream();copy(in,b,SealedProtocol.MAX_CONTENT+1024*1024);byte[] bytes=b.toByteArray();
            if(bytes.length>=JoinPhrase.PREFIX.length()&&JoinPhrase.joiningFile(new String(bytes,0,JoinPhrase.PREFIX.length(),java.nio.charset.StandardCharsets.US_ASCII)))return Packets.clean(new String(bytes,java.nio.charset.StandardCharsets.US_ASCII));return openPacket(bytes,route);}},
            value->{if(value instanceof String)openJoinFile((String)value);else afterOpened((Object[])value);});
    }
    /**
     * Opens a received package on the worker. Order matters: verify and decrypt without changing
     * anything; store the readable copy (unless view once) and the record; then delete the used
     * one-time key, store the sender's refill keys and adopt a newer carried roster; persist once.
     */
    private Object[] openPacket(byte[] packet,String route)throws Exception{
        Protocol.Group g=packetGroup(SealedProtocol.groupOf(packet));String id=SealedProtocol.idOf(packet);
        for(MessageRecord r:vault.history)if(r.group.equals(g.id)&&r.id.equals(id)&&!r.outgoing){if(r.kind.equals("once"))throw new SecurityException("This view-once message was already opened.");return append(openStored(r),false);}
        if(g.seen.contains(id))throw new SecurityException("This message was already opened on this phone.");
        SealedProtocol.Opened o=SealedProtocol.open(g,vault.identity,vault.pools,packet);
        if(RelayControl.is(o.name,o.mime)){
            SealedProtocol.accept(g,vault.pools,o);
            JoinProtocol.Roster roster=JoinProtocol.openCarrier(g,o.carrier);if(roster!=null&&JoinProtocol.adopt(g,roster,vault.identity,vault.pools))pruneKeys();
            g.seen.add(o.messageId);handleNote(g,o);persist();return null;
        }
        String plain=o.viewOnce?"":storePlain(o.body);
        MessageRecord record=new MessageRecord(o.messageId,g.id,o.sender,o.recipients,o.viewOnce?"once":"file",plain,o.name,o.mime,"",o.createdAt,o.expiresAt,false,o.reducedProtection(),o.everyone,o.mentions,route);
        SealedProtocol.accept(g,vault.pools,o);
        JoinProtocol.Roster roster=JoinProtocol.openCarrier(g,o.carrier);if(roster!=null&&JoinProtocol.adopt(g,roster,vault.identity,vault.pools))pruneKeys();
        g.seen.add(o.messageId);if(isOwner(g)){g.memberStatus.put(o.sender,"Joined");JoiningFlow.cancel(g.id,o.sender,vault.pendingInvites,vault.invitationCache);}remember(record);
        if(!o.viewOnce&&Inbox.typed(o.name,o.mime)&&o.body.length<=64*1024)texts.put(plain,new String(o.body,java.nio.charset.StandardCharsets.UTF_8));
        return new Object[]{record,o.body,preview(o.mime,o.name,o.body),true};
    }
    private static Object[] append(Object[] value,boolean fresh){return new Object[]{value[0],value[1],value[2],fresh};}
    /** A received message goes straight to its chat (whichever way it arrived); only view-once opens on its own screen. */
    private void afterOpened(Object[] value){
        if(value==null){render();Toast.makeText(this,"That was a relay note between phones, not a message.",Toast.LENGTH_SHORT).show();return;}
        MessageRecord r=(MessageRecord)value[0];boolean fresh=Boolean.TRUE.equals(value[3]);
        if(r.kind.equals("once")){showOpened(value);return;}
        if(value[2] instanceof Bitmap)((Bitmap)value[2]).recycle();if(value[1] instanceof byte[])Arrays.fill((byte[])value[1],(byte)0);
        Protocol.Group g=group(r.group);if(g==null)return;openChat(g,Inbox.key(r,ownId));
        Toast.makeText(this,fresh?(Inbox.mentions(r,ownId)?memberName(g,r.sender)+" mentioned you":"New message from "+memberName(g,r.sender)):"Already received. It is in this chat.",Toast.LENGTH_SHORT).show();
    }
    /** Deletes keys of people who are no longer trusted members of any group here (removed, blocked or group deleted). */
    private void pruneKeys(){vault.pools.forgetAllExcept(KeyPools.activeContacts(vault.groups,ownId));}
    private Object[] openStored(MessageRecord r)throws Exception{byte[] content=readPlain(r.payload);return new Object[]{r,content,preview(r.mime,r.name,content)};}
    /** Readable content for the in-app viewer stays in memory (FLAG_SECURE window). */
    private static Object preview(String mime,String name,byte[] content){
        int kind=Inbox.preview(mime,name,content.length);if(kind==Inbox.TEXT)return new String(content,java.nio.charset.StandardCharsets.UTF_8);
        if(kind!=Inbox.IMAGE)return null;BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(content,0,content.length,bounds);if(bounds.outWidth<=0||bounds.outHeight<=0)return null;
        int sample=1;while(Math.max(bounds.outWidth,bounds.outHeight)/sample>2048)sample*=2;BitmapFactory.Options o=new BitmapFactory.Options();o.inSampleSize=sample;return BitmapFactory.decodeByteArray(content,0,content.length,o);
    }

    private void showOpened(Object[] value){
        MessageRecord r=(MessageRecord)value[0];closeViewer();viewRecord=r;viewBytes=(byte[])value[1];viewMime=r.mime;viewTitle=Inbox.label(r);
        if(value[2] instanceof Bitmap)viewImage=(Bitmap)value[2];else if(value[2] instanceof String)viewText=(String)value[2];
        openViewer(r);
    }

    private void openViewer(MessageRecord r){
        chatGroup=r.group;chatKey=Inbox.key(r,ownId);selectPacketGroup(r.group);page="viewer";render();
        if(r.expiresAt>0)ui.postDelayed(()->{if(viewRecord==r){page="chat";closeViewer();render();if(foreground)Toast.makeText(this,"Message expired",Toast.LENGTH_SHORT).show();}},Math.max(0,r.expiresAt-System.currentTimeMillis()));
    }
    private void closeViewer(){
        viewRecord=null;viewTitle=null;viewText=null;if(viewImage!=null){viewImage.recycle();viewImage=null;}
        closeVerified();encryptedFile=null;
    }
    private void viewer(){
        MessageRecord r=viewRecord;Protocol.Group g=r==null?null:group(r.group);if(g==null){page="messages";messages();return;}String key=Inbox.key(r,ownId);
        body.addView(button("Back to chat",()->openChat(g,key)));
        title(viewTitle);note((r.outgoing?"To ":"From ")+(r.outgoing?(r.everyone?"everyone in "+g.name:chatName(g,key)):memberName(g,r.sender)+(r.everyone?" to everyone":""))+" · "+g.name+"\n"+when(r.createdAt)+" · "+expiryLabel(r.expiresAt)+(r.outgoing?"\n"+routeWords(r.route).substring(0,1).toUpperCase(Locale.ROOT)+routeWords(r.route).substring(1):"\nSender verified"));
        if(r.reduced)note("Reduced protection: "+(r.outgoing?"sent":"received")+" with a backup key because no one-time keys were left.");
        if(r.kind.equals("once"))note("View once: this is not kept. Leaving this screen removes it.");
        if(viewImage!=null){ImageView image=new ImageView(this);image.setImageBitmap(viewImage);image.setAdjustViewBounds(true);image.setContentDescription(viewTitle);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.setMargins(0,dp(8),0,dp(8));body.addView(image,p);}
        else if(viewText!=null){LinearLayout card=card();card.addView(label(viewText,17,WHITE));body.addView(card);}
        else if(viewBytes!=null){LinearLayout card=card();card.addView(label(r.name,17,WHITE));card.addView(label(formatSize(viewBytes.length)+"\nEnigma shows photos and text here. Save this file to open it with another app.",13,MUTED));body.addView(card);}
        if(viewBytes!=null)body.addView(viewImage==null&&viewText==null?primary("Save to device",this::saveRestored):button("Save to device",this::saveRestored));
        if(r.outgoing&&!expired(r)&&!r.packet.isEmpty()){body.addView(button("Send again another way",()->shareHistory(r)));body.addView(button("Save .enigma file (for USB)",()->saveEncrypted(r)));}
        if(viewBytes!=null)note("Save to device asks for your passphrase and writes a readable copy outside Enigma.");
    }
    private void saveRestored(){
        byte[] content=viewBytes;MessageRecord r=viewRecord;if(content==null||r==null)return;
        reauth("Unlock to save a readable copy",()->{if(viewBytes!=content)return;fileAction="restore";Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(r.mime.isEmpty()?"application/octet-stream":r.mime).putExtra(Intent.EXTRA_TITLE,Inbox.TEXT_NAME.equals(r.name)?"message.txt":r.name);beginHandoff();saveFile.launch(intent);});
    }
    private void saveEncrypted(MessageRecord r){
        try{checkHistoryPacket(r);encryptedFile=new File(historyDirectory(),r.packet);fileGroupId=r.group;preparedExpiresAt=r.expiresAt;fileAction="save-encrypted";
            beginHandoff();saveFile.launch(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,(Inbox.TEXT_NAME.equals(r.name)?"message":r.name)+".enigma"));}
        catch(Exception e){error(e.getMessage());}
    }

    /** Packets name their group, so receiving never depends on which group is selected on screen. */
    private Protocol.Group packetGroup(String id){Protocol.Group g=group(id);if(g==null)throw new SecurityException("This was encrypted for a group that is not on this device. Join that group first, then open it again.");return g;}
    private void selectPacketGroup(String id){Protocol.Group g=group(id);if(g!=null&&g!=selected){selected=g;chooseDefaultRecipient();}}

    private String expiryLabel(long expires){return expires==0?"No message expiry":System.currentTimeMillis()>=expires?"Expired":"Expires "+DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(new Date(expires));}
    /** Outgoing .enigma packages, kept for Share again. */
    private File historyDirectory()throws IOException{File directory=new File(getFilesDir(),"packages");if(!directory.exists() && !directory.mkdirs())throw new IOException("Could not prepare encrypted history");return directory;}
    /** Readable message content, each file encrypted under its own key derived from the vault master key. */
    private File plainDirectory()throws IOException{File directory=new File(getFilesDir(),"history");if(!directory.exists() && !directory.mkdirs())throw new IOException("Could not prepare encrypted history");return directory;}
    private String storePlain(byte[] content)throws Exception{
        String name=UUID.randomUUID()+".plain";byte[] key=vault.historyKey(name),nonce=Protocol.random(12);
        try(FileOutputStream out=new FileOutputStream(new File(plainDirectory(),name))){out.write(nonce);out.write(Protocol.aes(javax.crypto.Cipher.ENCRYPT_MODE,key,nonce,name.getBytes(java.nio.charset.StandardCharsets.UTF_8),content));out.getFD().sync();}
        finally{Arrays.fill(key,(byte)0);}return name;
    }
    private byte[] readPlain(String name)throws Exception{return readPlain(vault,name);}
    /** Also used off the main thread for photo previews, with the vault that was open when they were requested. */
    private byte[] readPlain(Vault v,String name)throws Exception{
        if(v==null)throw new SecurityException("Enigma locked");File f=new File(plainDirectory(),name);if(f.length()<28||f.length()>SealedProtocol.MAX_CONTENT+64)throw new SecurityException("Stored message is missing or damaged");
        byte[] all=new byte[(int)f.length()];try(DataInputStream in=new DataInputStream(new FileInputStream(f))){in.readFully(all);}
        byte[] key=v.historyKey(name);try{return Protocol.aes(javax.crypto.Cipher.DECRYPT_MODE,key,Arrays.copyOf(all,12),name.getBytes(java.nio.charset.StandardCharsets.UTF_8),Arrays.copyOfRange(all,12,all.length));}finally{Arrays.fill(key,(byte)0);}
    }
    /** Deletes stored files no record refers to. Never runs on a 0.6.0 vault awaiting Start fresh. */
    private void cleanupHistory(Vault v)throws Exception{
        if(v.legacy)return;HashSet<String> retained=new HashSet<>();for(MessageRecord r:v.history){retained.add(r.payload);retained.add(r.packet);}
        for(File dir:new File[]{historyDirectory(),plainDirectory()}){File[] files=dir.listFiles();if(files!=null)for(File f:files)if(!retained.contains(f.getName()))f.delete();}
    }
    private void remember(MessageRecord record)throws Exception{
        for(MessageRecord r:vault.history)if(r.id.equals(record.id) && r.group.equals(record.group)){persist();return;}
        vault.history.add(record);
        while(vault.history.size()>200)vault.history.remove(0);
        while(storedSize()>150L*1024*1024 && vault.history.size()>1)vault.history.remove(0);
        persist();cleanupHistory(vault);
    }
    private long storedSize()throws IOException{HashSet<String> names=new HashSet<>();long size=0;for(MessageRecord r:vault.history){if(names.add(r.payload)&&!r.payload.isEmpty())size+=new File(plainDirectory(),r.payload).length();if(names.add(r.packet)&&!r.packet.isEmpty())size+=new File(historyDirectory(),r.packet).length();}return size;}

    private void openHistory(MessageRecord r){
        if(r.kind.equals("once")){Toast.makeText(this,"View-once messages are not kept.",Toast.LENGTH_SHORT).show();return;}
        work(()->openStored(r),this::showOpened);
    }
    /** The same package again, by any route: receivers recognise its message ID, so it never shows twice. */
    private void shareHistory(MessageRecord r){try{
        checkHistoryPacket(r);
        routeDialog("Send again by",null,false,false,false,true,(route,chat,asDefault)->resend(r,route));
    }catch(Exception e){error(e.getMessage());}}
    /** Sends the stored package again by {@code route} (2.2.0: also straight to Signal when both relays are down). */
    private void resend(MessageRecord r,String route){Protocol.Group g=group(r.group);
        work(()->{checkHistoryPacket(r);byte[] packet;try(InputStream in=new FileInputStream(new File(historyDirectory(),r.packet))){ByteArrayOutputStream b=new ByteArrayOutputStream();copy(in,b,SealedProtocol.MAX_CONTENT+1024*1024);packet=b.toByteArray();}
            Object share;if(MessageRecord.ROUTE_RELAY.equals(route))share=Boolean.TRUE;else if(MessageRecord.ROUTE_TEXT.equals(route))share=SealedProtocol.toText(packet);else{File cached=cacheFile();boolean done=false;try{try(OutputStream out=new FileOutputStream(cached)){out.write(packet);}done=true;}finally{if(!done)cached.delete();}share=cached;}
            Arrays.fill(packet,(byte)0);
            MessageRecord x=current(r),updated=null;if(x!=null){updated=MessageRecord.ROUTE_RELAY.equals(route)?x.with(route,false):x.withRoute(route);vault.history.set(vault.history.indexOf(x),updated);persist();}return new Object[]{share,updated};},value->dispatch(route,value[0],chatName(g,Inbox.key(r,ownId)),(MessageRecord)value[1],null));
    }
    private void checkHistoryPacket(MessageRecord r)throws Exception{Protocol.Group g=group(r.group);if(g==null || r.packet.isEmpty() || System.currentTimeMillis()>=g.expires || (r.expiresAt>0 && System.currentTimeMillis()>=r.expiresAt))throw new SecurityException("This message has expired or its group is gone");}
    private void pickFile(String action){fileAction=action;beginHandoff();openFile.launch(new String[]{"*/*"});}
    private File cacheFile()throws IOException {File directory=new File(getCacheDir(),"encrypted");if(!directory.exists() && !directory.mkdirs())throw new IOException("Could not prepare file storage");return File.createTempFile("enigma-",".enigma",directory);}
    private void cleanupCache(){dropCameraFiles();File directory=new File(getCacheDir(),"encrypted");File[] files=directory.listFiles();if(files!=null)for(File file:files)if(file.lastModified()<System.currentTimeMillis()-86400000L)file.delete();}
    private void pickedFile(Uri uri){if("attach".equals(fileAction))attach(uri);else if("decrypt".equals(fileAction))receiveFile(uri,MessageRecord.ROUTE_FILE);}
    private void checkPreparedFile()throws Exception{Protocol.Group g=group(fileGroupId);if(g==null || System.currentTimeMillis()>=g.expires || (preparedExpiresAt>0 && System.currentTimeMillis()>=preparedExpiresAt))throw new SecurityException("This file has expired or its group is gone");}
    private void guide(){
        ScrollView scroll=new ScrollView(this);LinearLayout steps=column();steps.setPadding(dp(20),dp(10),dp(20),dp(10));scroll.addView(steps);
        String[][] sections={
            {"1. Protect and set up","Set an app passphrase (12+ characters). Tap Show passphrase to check it. Name your device, then complete five seconds of camera setup."},
            {"2. Create or join a group","Owner: Groups → Create a group → open it → Invite new recipient. Recipient: Groups → Join group. Joining copies the group's secret and member keys to the new phone, encrypted so only that phone can open it."},
            {"3. Nearby joining (recommended)","Owner: Invite new recipient → Nearby: scan or tap. Enigma starts a private hotspot with no Internet and shows one QR code. Recipient: Join group → Nearby: scan or tap, then tap Scan QR code or hold the phones back to back, and allow the connection if Android asks. Both phones show a six-digit check code: the owner taps Invite only if both codes match, then the recipient taps Join group. Keep both apps open; the code works once and expires after five minutes."},
            {"4. Same Wi-Fi","If both phones are already on the same private Wi-Fi, the owner can choose Nearby on the same Wi-Fi instead. The recipient still uses Nearby: scan or tap."},
            {"5. Joining from a distance","For someone who is not with you. Less secure than Nearby joining, because it relies on a passphrase; use Nearby when you can. First agree a passphrase of at least four words on a call or in person. Never send it in the same chat as the files, and use each passphrase once. Recipient: Join group → By Signal or file: make my request → choose how long the request lasts → type the passphrase → Share, and send the file to the owner (Signal, email, USB). Owner: tap the file in Signal (or Invite new recipient → By Signal or file: open their request), check the name, type the passphrase → Invite → Share, and send the invitation back. Recipient: tap the invitation to open it in Enigma → Join, then send the owner a message to finish. The invitation opens only if both passphrases match. If it does not open, the request is cancelled: agree a new passphrase and start again, and the owner removes the old invitation in Manage members."},
            {"6. Chats","Each group has a group chat: what you type there goes to everyone in the group. A direct chat goes only to one person, and a small chat only to the people in it. Start one with Chats → New chat, or Groups → a group → Manage members → Message. In a group or small chat, type @ to mention someone; they see it highlighted."},
            {"7. Send","Type in the chat and tap send. The first time, choose how it travels: Signal, email, another app, or Copy as text; Enigma remembers it for that chat (long-press send to change it). Enigma makes one .enigma package only the chat's people can open. + attaches a file or photo; the timer button sets disappearing and view-once. Each message uses a one-time key that is deleted after reading; Reduced protection (⚠) means none were left, and they refill as people reply."},
            {"8. Receive","Tap the .enigma file in Signal, email or Files and choose Enigma, or Chats → Open received. Enigma checks the sender and puts the message in the right chat, whichever way it came; a copy that arrives twice shows once. Tap a photo or file to open it; Save to device asks for your passphrase and that copy is outside Enigma. Pasted text works too. Messages that come through your relay arrive by themselves while Enigma is open, and each message says how it came (via relay, Signal, email). Enigma can't see whether another app delivered a message; messages sent by relay show ✓✓ when they arrive."},
            {"9. Unlock and reset","Unlocking takes your passphrase or fingerprint, then your 4-digit PIN. 5 wrong PINs, or the panic PIN (9999 until you change it), erase Enigma's keys and data at once. Device → Security & unlock enables fingerprint unlock and changes the passphrase, PIN or panic PIN. Backgrounding locks Enigma. Device → Reset app & delete local data requires the passphrase and typed RESET; it deletes local keys/groups/history. There is no recovery."}
        };
        for(String[] section:sections){steps.addView(label(section[0],17,GREEN));steps.addView(label(section[1],14,WHITE));}
        transientDialog=new AlertDialog.Builder(this).setTitle("How to use Enigma").setView(scroll).setPositiveButton("Got it",null).show();
    }
    private void confirmReset(){
        if(busy)return;
        EditText confirm=editor("Type RESET to delete local app data",false);limit(confirm,5);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Reset Enigma permanently?")
            .setMessage("Delete this device's private keys, groups, encrypted message/file history, setup and cache. Old encrypted content may become unreadable. Files exported or shared outside Enigma remain elsewhere. You will need to set up and pair again.\n\nType RESET to continue.")
            .setView(confirm).setNegativeButton("Keep my data",null).setPositiveButton("Delete local app data",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!confirm.getText().toString().equals("RESET")){confirm.setError("Type RESET exactly");return;}
            dialog.dismiss();if(message!=null)message.setText("");clearResult();PinLock.wipe(this);
            try{ActivityManager manager=(ActivityManager)getSystemService(ACTIVITY_SERVICE);if(manager==null || !manager.clearApplicationUserData())error("Android could not reset the app. Use Settings → Apps → Enigma → Storage → Clear data.");}catch(Exception e){error(e.getMessage());}
        }));transientDialog=dialog;dialog.show();
    }
    private void exportFile(Uri destination) {
        boolean restore="restore".equals(fileAction);byte[] content=viewBytes;File source=encryptedFile;
        if(restore?content==null:source==null){error("File workflow interrupted. Open the message again.");return;}
        work(()->{
            final int exportSession=session;try(OutputStream raw=getContentResolver().openOutputStream(destination,"wt")){
                OutputStream out=raw==null?null:new FilterOutputStream(raw){private void check(){if(sessionLocked||session!=exportSession)throw new SecurityException("Export cancelled because Enigma locked");}@Override public void write(byte[] b,int off,int len)throws IOException{check();out.write(b,off,len);}@Override public void write(int value)throws IOException{check();out.write(value);}};
                if(out==null)throw new IOException("Could not save to that location");
                if(restore)out.write(content);else{checkPreparedFile();try(InputStream in=new FileInputStream(source)){copy(in,out,SealedProtocol.MAX_CONTENT+1024*1024);}}out.flush();return true;
            }catch(Exception e){try{DocumentsContract.deleteDocument(getContentResolver(),destination);}catch(Exception ignored){}throw e;}
        },ok->{render();Toast.makeText(this,restore?"Readable file saved to your chosen location":"Encrypted file saved",Toast.LENGTH_LONG).show();});
    }
    private static void copy(InputStream in,OutputStream out,long max)throws IOException {byte[] buffer=new byte[65536];long total=0;int count;while((count=in.read(buffer))!=-1){if(count==0)throw new IOException("File provider stopped responding");total+=count;if(total>max)throw new IOException("File exceeds the size limit");out.write(buffer,0,count);}out.flush();}
    private void closeVerified(){if(viewBytes!=null){Arrays.fill(viewBytes,(byte)0);viewBytes=null;}}
    private String formatSize(long bytes){return bytes>=1048576?String.format(Locale.ROOT,"%.1f MB",bytes/1048576.0):String.format(Locale.ROOT,"%.1f KB",bytes/1024.0);}
    private void clearResult(){if(output!=null && output.getParent() instanceof View)body.removeView((View)output.getParent());output=null;}
    private EditText passwordEditor(String hint){EditText edit=editor(hint,false);edit.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);edit.setTypeface(android.graphics.Typeface.DEFAULT);limit(edit,128);return edit;}
    private View passwordField(EditText edit){
        LinearLayout field=column();field.addView(edit);CheckBox reveal=new CheckBox(this);reveal.setText("Show "+edit.getHint().toString().toLowerCase(Locale.ROOT));reveal.setTextColor(MUTED);reveal.setOnCheckedChangeListener((v,shown)->{int cursor=edit.getSelectionStart();edit.setTransformationMethod(shown?null:android.text.method.PasswordTransformationMethod.getInstance());edit.setSelection(Math.max(0,Math.min(cursor,edit.length())));});field.addView(reveal);return field;
    }
    private void lockScreen(){
        if(isDestroyed())return;body.removeAllViews();nav.removeAllViews();nav.setVisibility(View.VISIBLE);chatBar.removeAllViews();chatBar.setVisibility(View.GONE);composer.removeAllViews();composer.setVisibility(View.GONE);recipientActions.clear();output=null;message=null;progress.setVisibility(View.GONE);
        if(pendingSecret!=null){pinScreen();return;}
        boolean create=!passwordLock.configured();title(create?"Protect Enigma":"Unlock Enigma");note(create?"Use at least 12 characters. There is no password recovery.":"Enter your app passphrase, or use biometrics. Your PIN is asked next.");
        EditText password=passwordEditor(create?"New passphrase":"App passphrase");body.addView(passwordField(password));EditText confirm=create?passwordEditor("Repeat passphrase"):null;if(confirm!=null)body.addView(passwordField(confirm));
        EditText pin=create?pinEditor("4-digit PIN"):null,pinAgain=create?pinEditor("Repeat PIN"):null,panic=create?pinEditor("Panic PIN"):null;
        if(create){note("Every unlock needs your passphrase or fingerprint and then this PIN. After "+PinBox.MAX_ATTEMPTS+" wrong PINs Enigma erases itself.");body.addView(pin);body.addView(pinAgain);panic.setText(PinBox.DEFAULT_PANIC);note("Panic PIN: entering it instead of your PIN erases Enigma at once. It starts as "+PinBox.DEFAULT_PANIC+"; change it to something only you know.");body.addView(panic);body.addView(keypad(pin,pinAgain,panic));}
        body.addView(primary(create?"Protect my app":"Unlock",()->{
            char[] chars=password.getText().toString().toCharArray();if(create && (chars.length<12 || !password.getText().toString().equals(confirm.getText().toString()))){Arrays.fill(chars,'\0');password.setError("Use 12–128 characters and matching passphrases");return;}
            String pinValue=create?pin.getText().toString():null,panicValue=create?panic.getText().toString():null;
            if(create){String problem=pinProblem(pinValue,pinAgain.getText().toString(),panicValue);if(problem!=null){Arrays.fill(chars,'\0');pin.setError(problem);return;}}
            long wait=getPreferences(MODE_PRIVATE).getLong("retryAfter",0)-System.currentTimeMillis();if(wait>0){Arrays.fill(chars,'\0');error("Try again in "+((wait+999)/1000)+" seconds");return;}password.setText("");if(confirm!=null)confirm.setText("");if(create){pin.setText("");pinAgain.setText("");panic.setText("");}
            unlockWork(()->{byte[] key=null;boolean done=false;try{
                if(create){key=passwordLock.create(chars);byte[] master=Protocol.random(32);try{pinLock.set(key,pinValue,panicValue,master);Vault opened=new Vault(this,master);cleanupCache();cleanupHistory(opened);opened.save();done=true;return new Object[]{opened,key};}finally{Arrays.fill(master,(byte)0);}}
                key=passwordLock.unlock(chars);getPreferences(MODE_PRIVATE).edit().remove("failures").remove("retryAfter").apply();Object result=firstFactor(key);done=true;return result;
            }catch(Exception e){if(!create){int n=Math.min(10,getPreferences(MODE_PRIVATE).getInt("failures",0)+1);getPreferences(MODE_PRIVATE).edit().putInt("failures",n).putLong("retryAfter",System.currentTimeMillis()+Math.min(60000,1000L*(1L<<n))).apply();}throw new SecurityException(create?"Could not protect the vault. Your existing data was retained.":"Could not unlock. Check your passphrase; damaged data or missing device keys also prevent unlocking.",e);}finally{Arrays.fill(chars,'\0');if(!done&&key!=null)Arrays.fill(key,(byte)0);}},this::afterFirstFactor);
        }));
        if(!create && passwordLock.biometricConfigured())body.addView(button("Unlock with biometrics",()->biometric(false)));
        note("Forgotten passphrase? There is no bypass. Android Settings can clear this app's data to start over; that permanently loses local keys and data.");
    }
    private EditText pinEditor(String hint){EditText edit=editor(hint,false);edit.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);edit.setShowSoftInputOnFocus(false);edit.setGravity(Gravity.CENTER);edit.setTextSize(24);limit(edit,4);return edit;}
    /** On-screen number pad for the PIN fields, so the phone keyboard is never needed; types into whichever field has focus. */
    private LinearLayout keypad(EditText... fields){
        LinearLayout pad=column();pad.setPadding(0,dp(8),0,0);String[][] rows={{"1","2","3"},{"4","5","6"},{"7","8","9"},{"clear","0","\u232b"}};
        for(String[] keys:rows){LinearLayout row=new LinearLayout(this);for(String key:keys){
            Button b=button(key,()->{EditText target=fields[0];for(EditText f:fields)if(f.hasFocus())target=f;
                if(key.equals("\u232b")){int n=target.length();if(n>0)target.getText().delete(n-1,n);}else if(key.equals("clear"))target.setText("");else if(target.length()<4)target.append(key);target.setError(null);});
            b.setTextSize(20);b.setContentDescription(key.equals("\u232b")?"Delete":key.equals("clear")?"Clear":"Digit "+key);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(56),1);lp.setMargins(dp(4),dp(4),dp(4),dp(4));b.setLayoutParams(lp);row.addView(b);}
          pad.addView(row);}
        return pad;
    }
    private static String pinProblem(String pin,String again,String panic){
        if(!PinBox.valid(pin))return "Use exactly 4 digits";if(!pin.equals(again))return "PINs do not match";
        if(!PinBox.valid(panic))return "The panic PIN is 4 digits";if(pin.equals(panic))return "Your PIN and panic PIN must differ";return null;
    }
    /**
     * Worker thread, after the passphrase or biometrics released the first-factor secret: returns
     * the secret when a PIN is needed next, or {vault, secret} for an installation that has no PIN
     * yet (earlier versions; the PIN is then set before anything else).
     */
    private Object firstFactor(byte[] secret)throws Exception{
        boolean stale=false;
        if(pinLock.configured()){if(pinLock.state().belongsTo(secret))return secret;stale=true;}
        Vault opened=new Vault(this,secret);if(stale)pinLock.delete(); // PIN setup was interrupted before the passphrase changed
        cleanupCache();cleanupHistory(opened);opened.save();return new Object[]{opened,secret};
    }
    private void afterFirstFactor(Object result)throws Exception{
        if(result instanceof byte[]){wipeSecrets();pendingSecret=(byte[])result;pinScreen();return;}
        Object[] pair=(Object[])result;wipeSecrets();unlockSecret=(byte[])pair[1];openedVault((Vault)pair[0]);
    }
    private void wipeSecrets(){if(pendingSecret!=null)Arrays.fill(pendingSecret,(byte)0);if(unlockSecret!=null)Arrays.fill(unlockSecret,(byte)0);pendingSecret=null;unlockSecret=null;}
    private void pinScreen(){
        if(isDestroyed())return;body.removeAllViews();nav.removeAllViews();chatBar.removeAllViews();chatBar.setVisibility(View.GONE);composer.removeAllViews();composer.setVisibility(View.GONE);
        title("Enter your PIN");int left=PinBox.MAX_ATTEMPTS;try{left=pinLock.state().remaining();}catch(Exception ignored){}
        note(left<PinBox.MAX_ATTEMPTS?left+(left==1?" attempt":" attempts")+" left before Enigma erases itself.":"Second step: your 4-digit PIN.");
        EditText pin=pinEditor("PIN");body.addView(pin);body.addView(keypad(pin));pin.requestFocus();
        body.addView(primary("Unlock",()->{
            String value=pin.getText().toString();pin.setText("");if(!PinBox.valid(value)){pin.setError("Enter your 4-digit PIN");return;}
            byte[] secret=pendingSecret;if(secret==null){lockScreen();return;}byte[] copy=secret.clone();
            unlockWork(()->{byte[] master=null;try{master=pinLock.unlock(copy,value);Vault opened=new Vault(this,master);cleanupCache();cleanupHistory(opened);opened.save();return opened;}
                catch(PinLock.Wiped w){return "wiped";}finally{Arrays.fill(copy,(byte)0);if(master!=null)Arrays.fill(master,(byte)0);}},
                result->{if("wiped".equals(result)){erased();return;}byte[] s=pendingSecret;pendingSecret=null;unlockSecret=s;openedVault((Vault)result);});
        }));
        body.addView(button("Cancel",()->{wipeSecrets();lockScreen();}));
    }
    /** After the panic PIN or too many wrong PINs: keys and files are already gone; Android clears the rest. */
    private void erased(){
        wipeSecrets();vault=null;selected=null;
        try{ActivityManager manager=(ActivityManager)getSystemService(ACTIVITY_SERVICE);if(manager!=null&&manager.clearApplicationUserData())return;}catch(Exception ignored){}
        finishAndRemoveTask();
    }
    /** Installations from before the PIN (decision 12): set a PIN before anything else. */
    private void pinSetup(){
        title("Add an unlock PIN");
        note("Enigma now needs two steps to unlock: your passphrase or fingerprint, then a 4-digit PIN. After "+PinBox.MAX_ATTEMPTS+" wrong PINs Enigma erases itself.");
        EditText pass=passwordEditor("App passphrase");body.addView(passwordField(pass));EditText pin=pinEditor("New 4-digit PIN"),again=pinEditor("Repeat PIN"),panic=pinEditor("Panic PIN");
        body.addView(pin);body.addView(again);panic.setText(PinBox.DEFAULT_PANIC);note("Panic PIN: entering it instead of your PIN erases Enigma at once. It starts as "+PinBox.DEFAULT_PANIC+"; change it to something only you know.");body.addView(panic);body.addView(keypad(pin,again,panic));
        body.addView(primary("Save PIN",()->{
            String problem=pinProblem(pin.getText().toString(),again.getText().toString(),panic.getText().toString());if(problem!=null){pin.setError(problem);return;}
            char[] chars=pass.getText().toString().toCharArray();String pinValue=pin.getText().toString(),panicValue=panic.getText().toString();pass.setText("");pin.setText("");again.setText("");
            work(()->{byte[] current=null,next=Protocol.random(32),master=vault.copyMaster();boolean done=false;try{
                current=passwordLock.unlock(chars);if(!java.security.MessageDigest.isEqual(current,unlockSecret))throw new SecurityException("Incorrect passphrase");
                pinLock.set(next,pinValue,panicValue,master);
                try{passwordLock.replace(chars,next);}catch(Exception e){pinLock.delete();throw e;}
                done=true;return next;
            }catch(Exception e){throw new SecurityException("PIN not saved. Check your passphrase.",e);}finally{Arrays.fill(chars,'\0');Arrays.fill(master,(byte)0);if(current!=null)Arrays.fill(current,(byte)0);if(!done)Arrays.fill(next,(byte)0);}},
                next->{if(unlockSecret!=null)Arrays.fill(unlockSecret,(byte)0);unlockSecret=next;render();Toast.makeText(this,"PIN saved. Biometric unlock was turned off; turn it on again in Device → Security & unlock.",Toast.LENGTH_LONG).show();});
        }));
        body.addView(button("Lock Enigma",this::lockNow));
    }
    private void changePin(){reauth("Confirm PIN change",()->{
        LinearLayout view=column();EditText pin=pinEditor("New 4-digit PIN"),again=pinEditor("Repeat PIN"),panic=pinEditor("Panic PIN");view.addView(pin);view.addView(again);view.addView(panic);view.addView(keypad(pin,again,panic));
        try{panic.setText(pinLock.state().panic);}catch(Exception ignored){}
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Change PIN or panic PIN").setView(view).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String problem=pinProblem(pin.getText().toString(),again.getText().toString(),panic.getText().toString());if(problem!=null){pin.setError(problem);return;}
            String pinValue=pin.getText().toString(),panicValue=panic.getText().toString();dialog.dismiss();
            work(()->{byte[] master=vault.copyMaster();try{pinLock.set(unlockSecret,pinValue,panicValue,master);return true;}finally{Arrays.fill(master,(byte)0);}},ok->{render();Toast.makeText(this,"PIN saved",Toast.LENGTH_LONG).show();});
        }));transientDialog=dialog;dialog.show();
    });}
    private void openedVault(Vault opened)throws Exception{
        if(!foreground){opened.close();lockScreen();return;}vault=opened;sessionLocked=false;ownId=opened.identity==null?null:opened.identity.fingerprint();broken=false;startMotion();
        if(!opened.groups.isEmpty())selected=opened.groups.get(0);if(group(restoredGroup)!=null)selected=group(restoredGroup);chooseDefaultRecipient();render();if(opened.setupCompleted&&pinLock.configured())handleIncoming();startRelay();
    }
    private void lockNow(){
        stopNearby();
        session++;sessionLocked=true;handoff=false;pendingHandover=null;pendingDraft=null;handingOver=false;undoRecord=null;undoDraft=null;for(int ri=0;ri<RELAYS;ri++){relayPolling[ri]=-1;relayLink.set(ri,"");relayStatus.set(ri,"");relayRun.incrementAndGet(ri);}biometricAttempt++;wipeSecrets();if(biometricPrompt!=null){biometricPrompt.cancelAuthentication();biometricPrompt=null;}if(vault==null){if(transientDialog!=null)transientDialog.dismiss();setEnabled(root,true);lockScreen();return;}Vault previous=vault;restoredGroup=selected==null?null:selected.id;vault=null;selected=null;recipients.clear();stopMotion();
        if(transientDialog!=null)transientDialog.dismiss();transientDialog=null;if(message!=null)message.setText("");clearResult();sendUri=null;sendName=null;dropCameraFiles();viewRecord=null;viewTitle=null;viewText=null;if(viewImage!=null){viewImage.recycle();viewImage=null;}if("viewer".equals(page))page="chat";closeVerified();encryptedFile=null;draft=new android.text.SpannableStringBuilder();texts.clear();
        worker.execute(previous::close);if(!isDestroyed()){setEnabled(root,true);lockScreen();}
        for(Bitmap b:thumbs.values())b.recycle();thumbs.clear();
    }
    /** Accelerometer and gyroscope readings feed key generation while unlocked; no permission needed. */
    private void startMotion(){
        if(motion!=null)return;sensors=(SensorManager)getSystemService(SENSOR_SERVICE);if(sensors==null)return;
        motion=new SensorEventListener(){public void onSensorChanged(SensorEvent e){entropy.addMotion(e.sensor.getType(),e.timestamp,e.values);}public void onAccuracyChanged(Sensor s,int accuracy){}};
        for(int type:new int[]{Sensor.TYPE_ACCELEROMETER,Sensor.TYPE_GYROSCOPE}){Sensor s=sensors.getDefaultSensor(type);if(s!=null)sensors.registerListener(motion,s,SensorManager.SENSOR_DELAY_UI);}
    }
    private void stopMotion(){if(sensors!=null&&motion!=null)sensors.unregisterListener(motion);motion=null;}
    private void beginHandoff(){beginHandoff(120000);}
    private void beginHandoff(long duration){handoff=true;handoffId++;handoffUntil=SystemClock.elapsedRealtime()+duration;int generation=session;ui.postDelayed(()->{if(handoff && generation==session && SystemClock.elapsedRealtime()>=handoffUntil)lockNow();},duration+100);}
    private void returnedFromHandoff(){if(handoff && SystemClock.elapsedRealtime()>handoffUntil)lockNow();handoff=false;}
    private void reauth(String title,Runnable after){
        if(vault==null)return;long delay=getPreferences(MODE_PRIVATE).getLong("retryAfter",0)-System.currentTimeMillis();if(delay>0){error("Try again in "+((delay+999)/1000)+" seconds");return;}EditText pass=passwordEditor("App passphrase");int generation=session;
        transientDialog=new AlertDialog.Builder(this).setTitle(title).setView(passwordField(pass)).setNegativeButton("Cancel",null).setPositiveButton("Unlock",(d,w)->{char[] chars=pass.getText().toString().toCharArray();pass.setText("");work(()->{byte[] key=null;try{key=passwordLock.unlock(chars);getPreferences(MODE_PRIVATE).edit().remove("failures").remove("retryAfter").apply();return true;}catch(Exception e){int n=Math.min(10,getPreferences(MODE_PRIVATE).getInt("failures",0)+1);getPreferences(MODE_PRIVATE).edit().putInt("failures",n).putLong("retryAfter",System.currentTimeMillis()+Math.min(60000,1000L*(1L<<n))).apply();throw new SecurityException("Incorrect passphrase or unavailable device key");}finally{Arrays.fill(chars,'\0');if(key!=null)Arrays.fill(key,(byte)0);}},ok->{if(generation==session && !sessionLocked)after.run();});}).show();
    }
    private void changePassword(){reauth("Confirm current passphrase",()->{
        LinearLayout view=column();EditText next=passwordEditor("New passphrase"),again=passwordEditor("Repeat new passphrase");view.addView(passwordField(next));view.addView(passwordField(again));
        transientDialog=new AlertDialog.Builder(this).setTitle("Change app passphrase").setView(view).setNegativeButton("Cancel",null).setPositiveButton("Change",(d,w)->{char[] chars=next.getText().toString().toCharArray();boolean same=next.getText().toString().equals(again.getText().toString());next.setText("");again.setText("");if(chars.length<12 || !same){Arrays.fill(chars,'\0');error("Use matching passphrases of 12–128 characters");return;}work(()->{byte[] key=unlockSecret.clone();try{passwordLock.replace(chars,key);return true;}finally{Arrays.fill(chars,'\0');Arrays.fill(key,(byte)0);}},ok->{render();Toast.makeText(this,"Passphrase changed; biometric unlock disabled",Toast.LENGTH_LONG).show();});}).show();
    });}
    private void biometric(boolean enable){
        if(busy)return;
        int available=BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG);
        if(available!=BiometricManager.BIOMETRIC_SUCCESS){error(available==BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED?"Add a fingerprint in Android Settings first, then try again.":"Strong biometrics are unavailable right now. Use your app passphrase.");return;}
        final int generation=session,attempt=++biometricAttempt;
        try{
            javax.crypto.Cipher cipher=enable?passwordLock.enableBiometricCipher():passwordLock.biometricUnlockCipher();
            biometricPrompt=new BiometricPrompt(this,ContextCompat.getMainExecutor(this),new BiometricPrompt.AuthenticationCallback(){
                @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result){
                    if(generation!=session||attempt!=biometricAttempt||result.getCryptoObject()==null)return;biometricPrompt=null;
                    runWork(()->{byte[] key=enable?unlockSecret.clone():passwordLock.finishBiometricUnlock(result.getCryptoObject().getCipher());boolean kept=false;try{if(enable){passwordLock.finishBiometricEnable(result.getCryptoObject().getCipher(),key);return null;}Object next=firstFactor(key);kept=true;return next;}finally{if(!kept)Arrays.fill(key,(byte)0);}},v->{if(enable){render();Toast.makeText(MainActivity.this,"Biometric unlock enabled",Toast.LENGTH_LONG).show();}else afterFirstFactor(v);},!enable);
                }
                @Override public void onAuthenticationError(int code,CharSequence reason){if(attempt!=biometricAttempt)return;biometricPrompt=null;if(code!=BiometricPrompt.ERROR_USER_CANCELED&&code!=BiometricPrompt.ERROR_CANCELED&&code!=BiometricPrompt.ERROR_NEGATIVE_BUTTON)error(reason.toString());}
            });
            BiometricPrompt.PromptInfo info=new BiometricPrompt.PromptInfo.Builder().setTitle(enable?"Enable biometric unlock":"Unlock Enigma").setSubtitle("Use your enrolled fingerprint").setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).setNegativeButtonText("Use passphrase").build();
            biometricPrompt.authenticate(info,new BiometricPrompt.CryptoObject(cipher));
        }catch(Exception e){error("Biometric key unavailable. Unlock with your passphrase, then disable and enable biometric unlock again.");}
    }
    private void persist()throws Exception {if(sessionLocked||vault==null)throw new SecurityException("Enigma locked; action cancelled");try{vault.save();}catch(Exception e){broken=true;throw new SecurityException("Could not save securely. Close and reopen the app before continuing.",e);}}
    private <T> void work(Job<T> job,Success<T> success){runWork(job,success,false);}
    private <T> void unlockWork(Job<T> job,Success<T> success){runWork(job,success,true);}
    private <T> void runWork(Job<T> job,Success<T> success,boolean unlocking) {
        if(sessionLocked && !unlocking){error("Unlock Enigma first");return;}
        if(busy || broken){if(broken)error("Close and reopen the app to reload its secure vault.");return;}
        final int generation=session;busy=true;setEnabled(root,false);progress.setText("Working…");progress.setVisibility(View.VISIBLE);
        worker.execute(()->{try{T result=job.run();ui.post(()->{busy=false;if(isDestroyed()||generation!=session){discardResult(result);return;}setEnabled(root,true);refreshSendActions();progress.setVisibility(View.GONE);try{success.run(result);}catch(Exception e){error(e.getMessage());}redrawIfWaiting();});}catch(Exception e){ui.post(()->{busy=false;if(isDestroyed()||generation!=session)return;setEnabled(root,true);refreshSendActions();progress.setText("Action needs attention");redrawIfWaiting();error(friendly(e));});}});
    }
    /** A relay message arrived during work: draw it now, unless more work started meanwhile. */
    private void redrawIfWaiting(){if(!redrawAfterWork||busy)return;redrawAfterWork=false;if(vault!=null&&(page.equals("messages")||page.equals("chat")))render();}
    private void discardResult(Object result){if(result instanceof Bitmap)((Bitmap)result).recycle();else if(result instanceof Protocol.Group)Arrays.fill(((Protocol.Group)result).seed,(byte)0);else if(result instanceof Object[])for(Object item:(Object[])result)discardResult(item);else if(result instanceof AutoCloseable)try{((AutoCloseable)result).close();}catch(Exception ignored){}else if(result instanceof File)((File)result).delete();else if(result instanceof byte[])Arrays.fill((byte[])result,(byte)0);}
    private void setEnabled(View view,boolean enabled){view.setEnabled(enabled);if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++)setEnabled(group.getChildAt(i),enabled);}}
    /** Parsing failures (wrong version, other keys, damaged file) get one plain explanation instead of a low-level message. */
    private static String friendly(Exception e){
        if(e instanceof EOFException||(e instanceof IOException&&!(e instanceof FileNotFoundException)))return "This is not an Enigma message this version can open. It may come from an older Enigma version, be made for different keys or a different group, or be damaged. Nothing was opened.";
        return e.getMessage();
    }
    private void error(String text){if(!isDestroyed())transientDialog=new AlertDialog.Builder(this).setTitle("Action could not be completed").setMessage(text==null?"Invalid or unsupported encrypted data":text).setPositiveButton("OK",null).show();}
    private interface NameAction{void run(String value);}
    private void editName(String title,String initial,int max,NameAction action){EditText name=editor(title,false);name.setText(initial);limit(name,max);AlertDialog dialog=new AlertDialog.Builder(this).setTitle(title).setView(name).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{String value=name.getText().toString().trim();if(value.isEmpty()){name.setError("Enter a name");return;}dialog.dismiss();action.run(value);}));transientDialog=dialog;dialog.show();}
    private void limit(EditText field,int max){field.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(max)});}
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private LinearLayout row(View left,View right){LinearLayout row=new LinearLayout(this);LinearLayout.LayoutParams a=new LinearLayout.LayoutParams(0,-2,1),b=new LinearLayout.LayoutParams(0,-2,1);a.setMargins(0,dp(6),0,dp(4));b.setMargins(dp(8),dp(6),0,dp(4));row.addView(left,a);row.addView(right,b);return row;}
    private LinearLayout column(){LinearLayout view=new LinearLayout(this);view.setOrientation(LinearLayout.VERTICAL);return view;}
    private TextView label(String text,int size,int color){TextView view=new TextView(this);view.setText(text);view.setTextSize(size);view.setTextColor(color);view.setPadding(0,dp(5),0,dp(5));return view;}
    private void title(String text){TextView view=label(text,27,WHITE);view.setTypeface(null,Typeface.BOLD);body.addView(view);}
    private void note(String text){body.addView(label(text,14,MUTED));}
    private TextView tight(TextView view){view.setPadding(0,dp(1),0,dp(1));return view;}
    private Button pill(String text,Runnable action){Button b=button(text,action);b.setTextSize(13);b.setMinHeight(dp(38));b.setMinimumHeight(dp(38));b.setMinWidth(0);b.setMinimumWidth(0);b.setPadding(dp(12),0,dp(12),0);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,dp(38));p.setMargins(dp(6),0,0,0);b.setLayoutParams(p);return b;}
    private Button iconButton(String text,String description,Runnable action){Button b=button(text,action);b.setTextSize(18);b.setContentDescription(description);b.setMinWidth(0);b.setMinimumWidth(0);b.setMinHeight(0);b.setMinimumHeight(0);b.setPadding(0,0,0,0);b.setLayoutParams(new LinearLayout.LayoutParams(dp(44),dp(44)));return b;}
    private void stat(LinearLayout parent,String name,String value){LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);row.addView(label(name,13,MUTED),new LinearLayout.LayoutParams(0,-2,1));TextView right=label(value,13,WHITE);right.setGravity(Gravity.END);row.addView(right,new LinearLayout.LayoutParams(0,-2,1));parent.addView(row);}
    private GradientDrawable shape(int color,int radius,int border){GradientDrawable drawable=new GradientDrawable();drawable.setColor(color);drawable.setCornerRadius(dp(radius));if(border!=0)drawable.setStroke(dp(1),border);return drawable;}
    private LinearLayout card(){LinearLayout view=column();view.setPadding(dp(16),dp(14),dp(16),dp(14));view.setBackground(shape(CARD,18,LINE));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.setMargins(0,dp(12),0,dp(8));view.setLayoutParams(p);return view;}
    private Button button(String text,Runnable action){Button b=new Button(this);b.setText(text);b.setTextColor(GREEN);b.setTextSize(14);b.setAllCaps(false);b.setMinHeight(dp(50));b.setMinimumHeight(dp(50));b.setBackground(shape(CARD,12,LINE));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.setMargins(0,dp(6),0,dp(4));b.setLayoutParams(p);b.setOnClickListener(v->action.run());return b;}
    private Button primary(String text,Runnable action){Button b=button(text,action);b.setTextColor(BG);b.setTypeface(null,Typeface.BOLD);b.setBackground(shape(GREEN,12,0));return b;}
    private EditText editor(String hint,boolean multiline){EditText e=new EditText(this);e.setHint(hint);e.setHintTextColor(MUTED);e.setTextColor(WHITE);e.setTextSize(16);e.setPadding(dp(14),dp(14),dp(14),dp(14));e.setBackground(shape(CARD,12,LINE));e.setGravity(Gravity.TOP);e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|(multiline?InputType.TYPE_TEXT_FLAG_MULTI_LINE:0));e.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);e.setSaveEnabled(false);e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);return e;}
    private String pretty(String value){StringBuilder b=new StringBuilder();for(int i=0;i<value.length();i+=8){if(i>0)b.append(' ');b.append(value,i,Math.min(i+8,value.length()));}return b.toString();}
    private void badge(String text,boolean ready){ShieldView shield=new ShieldView(this,ready);body.addView(shield,new LinearLayout.LayoutParams(-1,dp(170)));TextView status=label(text,11,GREEN);status.setGravity(Gravity.CENTER);body.addView(status);}
    private final class ShieldView extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);private final boolean ready;
        ShieldView(Context context,boolean ready){super(context);this.ready=ready;setContentDescription(ready?"Encryption ready shield":"Device setup shield");}
        @Override protected void onDraw(Canvas canvas){super.onDraw(canvas);float x=getWidth()/2f,y=getHeight()/2f,r=dp(69);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(dp(1));paint.setColor(LINE);canvas.drawCircle(x,y,r,paint);canvas.drawCircle(x,y,r-dp(9),paint);paint.setStrokeWidth(dp(3));paint.setColor(ready?GREEN:MUTED);canvas.drawArc(x-r,y-r,x+r,y+r,-88,ready?340:210,false,paint);Path path=new Path();path.moveTo(x,y-dp(43));path.lineTo(x+dp(34),y-dp(29));path.lineTo(x+dp(30),y+dp(9));path.quadTo(x+dp(24),y+dp(33),x,y+dp(47));path.quadTo(x-dp(24),y+dp(33),x-dp(30),y+dp(9));path.lineTo(x-dp(34),y-dp(29));path.close();paint.setStyle(Paint.Style.FILL);paint.setColor(0xff12372f);canvas.drawPath(path,paint);paint.setStyle(Paint.Style.STROKE);paint.setColor(GREEN);paint.setStrokeWidth(dp(2));canvas.drawPath(path,paint);canvas.drawArc(x-dp(10),y-dp(20),x+dp(10),y+dp(2),180,180,false,paint);paint.setStyle(Paint.Style.FILL);canvas.drawRoundRect(x-dp(15),y-dp(5),x+dp(15),y+dp(19),dp(4),dp(4),paint);paint.setColor(BG);canvas.drawCircle(x,y+dp(5),dp(3),paint);canvas.drawRect(x-dp(1),y+dp(5),x+dp(1),y+dp(12),paint);}
    }
    @Override protected void onResume(){super.onResume();foreground=true;if(handoff && (SystemClock.elapsedRealtime()>handoffUntil || ((android.app.KeyguardManager)getSystemService(KEYGUARD_SERVICE)).isKeyguardLocked()))lockNow();if(vault==null)lockScreen();
        else if(handoff&&handingOver){handoff=false;handingOver=false;if(pendingHandover!=null)ui.post(this::afterHandover);else pendingDraft=null;}
        else{if(handoff&&handoffId==pausedHandoff)handoff=false;pausedHandoff=-1;if(nearbyJoin!=null&&!nearbyJoin.closed())nearbyJoin.activityResumed();}}
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);takeIntent(intent);if(vault!=null&&vault.setupCompleted&&!busy)handleIncoming();}
    /** A .enigma file or text packet opened or shared from another app; handled after unlock. Only content:// from other apps is read. */
    @SuppressWarnings("deprecation")
    private void takeIntent(Intent intent){
        if(intent==null)return;String action=intent.getAction();Uri uri=null;
        if(Intent.ACTION_VIEW.equals(action))uri=intent.getData();
        else if(Intent.ACTION_SEND.equals(action)){Object stream=intent.getParcelableExtra(Intent.EXTRA_STREAM);if(stream instanceof Uri)uri=(Uri)stream;else{CharSequence text=intent.getCharSequenceExtra(Intent.EXTRA_TEXT);if(text!=null&&text.length()<=80000){incomingText=text.toString();incomingUri=null;}}}
        if(uri!=null&&"content".equals(uri.getScheme())&&!(getPackageName()+".files").equals(uri.getAuthority())){incomingUri=uri;incomingText=null;incomingRoute=routeFrom(getReferrer());}
    }
    private void handleIncoming(){
        Uri uri=incomingUri;String text=incomingText;incomingUri=null;incomingText=null;
        if(uri!=null){fileAction="decrypt";receiveFile(uri,incomingRoute);incomingRoute=MessageRecord.ROUTE_FILE;}else if(text!=null){page="receive";render();openPasted(text);}
    }
    @Override protected void onPause(){foreground=false;super.onPause();if(message!=null)message.setText("");clearResult();if(!handoff)lockNow();else pausedHandoff=handoffId;}
    @Override protected void onDestroy(){stopNearby();unregisterReceiver(screenLock);Vault previous=vault;vault=null;if(previous!=null)worker.execute(previous::close);stopMotion();closeVerified();worker.shutdown();thumbWorker.shutdown();super.onDestroy();}
    /** Back goes from a chat (or its screens) to the chat list, as in other messengers. */
    @SuppressWarnings("deprecation")
    @Override public void onBackPressed(){
        if(vault!=null&&!busy){
            if(page.equals("viewer")&&viewRecord!=null){Protocol.Group g=group(viewRecord.group);if(g!=null){openChat(g,Inbox.key(viewRecord,ownId));return;}}
            if(page.equals("chat")||page.equals("new-chat")||page.equals("receive")||page.equals("viewer")){page="messages";render();return;}
            if(page.equals("members")||page.equals("group-details")){page="groups";render();return;}
            if(page.equals("security")||page.equals("relay")){page="identity";render();return;}
        }
        super.onBackPressed();
    }
}
