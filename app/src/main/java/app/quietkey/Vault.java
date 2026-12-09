package app.quietkey;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/**
 * At-rest vault: JSON encrypted under the passphrase-derived master key (whose envelope is also
 * wrapped by a non-exportable Keystore AES key). Since 0.7.0 it holds the Ed25519/X25519 identity
 * and key pools (decision 7: vault only, so camera/motion randomness is mixed into every key).
 * Version 3 holds hybrid (Ed25519/ML-DSA, X25519/ML-KEM) keys. An older vault (version 1: 0.6.0
 * RSA; version 2: early 0.7.0 test builds without ML-KEM/ML-DSA) is kept untouched as
 * {@link #legacy} until the owner chooses Start fresh; it is never silently erased.
 */
public final class Vault implements AutoCloseable {
    private static final String STORAGE = "quietkey.vault.v1";
    private final AtomicFile file;
    private final KeyStore ks;
    private byte[] master;
    private boolean closed;
    public final ArrayList<Protocol.Group> groups = new ArrayList<>();
    public final ArrayList<MessageRecord> history=new ArrayList<>();
    public Identity identity;
    public KeyPools pools=new KeyPools();
    public boolean legacy;
    private JSONObject legacyRoot;
    public String deviceName="This device", personalGroupId;
    public boolean setupCompleted;
    public long setupCapturedAt;
    public String joiningRequest="";
    /** 2.5.0: this phone's CPace scalar and public value for a remote (file) joining request, so the owner's invitation can be opened days later. No passphrase is kept. */
    public String joiningKey="";
    /** 2.5.0, owner: each remote-joining passphrase admits one request (hash of the passphrase → request ID). */
    public final LinkedHashMap<String,String> joinPhrasesUsed=new LinkedHashMap<>();
    public final HashSet<String> pairingUsed=new HashSet<>();
    public final LinkedHashMap<String,String> pendingInvites=new LinkedHashMap<>();
    public final LinkedHashMap<String,JoiningFlow.Invitation> invitationCache=new LinkedHashMap<>();
    /** 2.0.0: how each conversation sends by default (group id + newline + conversation key → route), when the owner chose Remember. */
    public final LinkedHashMap<String,String> routes=new LinkedHashMap<>();
    /** 2.0.1: the route for chats without their own choice ("" = ask), and the relay server's setup link ("" = none; one relay for every group). */
    public String defaultRoute="",relay="",relay2=""; // 2.2.0: relay2 is the secondary (backup) relay
    /**
     * 2.1.0: members who told this phone (in an encrypted, signed note) that they collect messages from
     * a relay: fingerprint → that relay's key pin. And the members this phone has told, as
     * "fingerprint|pin", so each is told once per relay.
     */
    public final LinkedHashMap<String,String> relayPeers=new LinkedHashMap<>();
    public final LinkedHashSet<String> relayTold=new LinkedHashSet<>();
    public Vault(Context context) throws Exception {
        this(context,null);
    }
    public Vault(Context context,byte[] masterKey) throws Exception {
        if(masterKey==null && new PasswordLock(context).configured())throw new SecurityException("Unlock Enigma first");
        if(masterKey!=null){if(masterKey.length!=32)throw new SecurityException("Invalid vault key");master=masterKey.clone();}
        file = new AtomicFile(new File(context.getFilesDir(), "groups.qkv"));
        ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null);
        boolean stored = file.getBaseFile().exists() || new File(file.getBaseFile()+".bak").exists();
        if (stored && !ks.containsAlias(STORAGE)) throw new SecurityException("Vault keys unavailable. Recovery requires pairing again on a new installation");
        if (!ks.containsAlias(STORAGE)) {
            KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(STORAGE, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            generator.generateKey();
        }
        if (stored) {load();if(master!=null && file.readFully()[0]==1)save();}
    }
    private void live(){if(closed)throw new IllegalStateException("Vault is locked");}
    /** Key for one history file: readable content is only ever stored encrypted under the master key. */
    public synchronized byte[] historyKey(String file) throws Exception { live(); if(master==null)throw new IllegalStateException("Set an app password first"); return Protocol.hkdf(master,file.getBytes(StandardCharsets.UTF_8),"Enigma/history-file/v1".getBytes(StandardCharsets.UTF_8)); }
    /** 0.6.0 → 0.7.0: after explicit confirmation, replace the RSA-era groups and history with a fresh start. */
    public synchronized void startFresh() { live(); legacy=false; legacyRoot=null; for(Protocol.Group g:groups)Arrays.fill(g.seed,(byte)0); groups.clear(); history.clear(); routes.clear(); defaultRoute=""; relay=""; relay2=""; relayPeers.clear(); relayTold.clear(); joiningRequest=""; joiningKey=""; pendingInvites.clear(); invitationCache.clear(); personalGroupId=null; setupCompleted=false; setupCapturedAt=0; if(identity!=null)identity.destroy(); identity=null; pools.destroy(); pools=new KeyPools(); }
    public synchronized byte[] copyMaster(){live();if(master==null)throw new IllegalStateException("Set an app password first");return master.clone();}
    @Override public synchronized void close(){closed=true;if(master!=null)Arrays.fill(master,(byte)0);master=null;for(Protocol.Group g:groups)Arrays.fill(g.seed,(byte)0);groups.clear();history.clear();routes.clear();defaultRoute="";relay="";relay2="";relayPeers.clear();relayTold.clear();joiningRequest="";joiningKey="";joinPhrasesUsed.clear();pendingInvites.clear();invitationCache.clear();pairingUsed.clear();if(identity!=null)identity.destroy();identity=null;pools.destroy();legacyRoot=null;}
    private SecretKey storageKey() throws Exception { return (SecretKey) ks.getKey(STORAGE, null); }
    private void load() throws Exception {
        byte[] bytes = file.readFully();
        if (bytes.length < 29 || bytes.length > 24000000 || (bytes[0] != 1 && bytes[0]!=2)) throw new SecurityException("Invalid vault file");
        if(bytes[0]==2 && master==null)throw new SecurityException("Unlock Enigma first");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,bytes[0]==1?storageKey():new javax.crypto.spec.SecretKeySpec(master,"AES"), new GCMParameterSpec(128, Arrays.copyOfRange(bytes, 1, 13)));
        cipher.updateAAD((bytes[0]==1?"QuietKey-vault-v1":"Enigma-vault-v2").getBytes(StandardCharsets.UTF_8));
        byte[] clear = cipher.doFinal(Arrays.copyOfRange(bytes, 13, bytes.length));
        JSONObject root;
        try { root = new JSONObject(new String(clear, StandardCharsets.UTF_8)); } finally { Arrays.fill(clear, (byte)0); }
        int version=root.getInt("version");if (version < 1 || version > 3) throw new SecurityException("Unsupported vault version");
        deviceName=root.optString("deviceName","This device");
        if(version<3){legacy=true;legacyRoot=root;return;}
        if(root.has("identity")){byte[] id=Protocol.un64(root.getString("identity"));try{identity=Identity.restore(id);}finally{Arrays.fill(id,(byte)0);}}
        if(root.has("keyPools"))pools=KeyPools.decode(Protocol.un64(root.getString("keyPools")));
        setupCompleted=root.optBoolean("setupCompleted",false);
        personalGroupId=root.optString("personalGroupId",null);
        setupCapturedAt=root.optLong("setupCapturedAt",0);
        joiningRequest=root.optString("joiningRequest","");joiningKey=root.optString("joiningKey","");
        JSONArray used=root.optJSONArray("pairingUsed");if(used!=null){if(used.length()>10000)throw new SecurityException("Joining history full");for(int i=0;i<used.length();i++)pairingUsed.add(used.getString(i));}
        JSONObject phrases=root.optJSONObject("joinPhrasesUsed");if(phrases!=null){if(phrases.length()>JoinPhrase.MAX_USED)throw new SecurityException("Joining history full");Iterator<String> it=phrases.keys();while(it.hasNext()){String tag=it.next();joinPhrasesUsed.put(tag,phrases.getString(tag));}}
        JSONObject pending=root.optJSONObject("pendingInvites");if(pending!=null){if(pending.length()>10000)throw new SecurityException("Too many invitations");Iterator<String> it=pending.keys();while(it.hasNext()){String id=it.next();pendingInvites.put(id,pending.getString(id));}}
        JSONObject invitations=root.optJSONObject("invitationCache");
        if(invitations!=null){if(invitations.length()>JoiningFlow.MAX_PENDING)throw new SecurityException("Too many saved invitations");Iterator<String> ids=invitations.keys();while(ids.hasNext()){String id=ids.next();JSONObject item=invitations.getJSONObject(id);String request=item.getString("request"),packet=item.getString("packet");if(request.length()>JoinProtocol.MAX_REQUEST||packet.length()>JoinProtocol.MAX_INVITATION)throw new SecurityException("Invalid saved invitation");invitationCache.put(id,new JoiningFlow.Invitation(request,item.getString("group"),item.getString("member"),packet,item.getLong("expires"),item.getLong("revision")));}}
        JSONArray list = root.getJSONArray("groups");
        if (list.length() > 30) throw new SecurityException("Too many groups");
        HashSet<String> ids = new HashSet<>();
        for (int i=0;i<list.length();i++) {
            JSONObject item = list.getJSONObject(i);
            Protocol.Group g = new Protocol.Group(item.getString("id"), item.getString("name"), Protocol.un64(item.getString("seed")), item.getLong("expires"), item.getString("owner"));
            if (!ids.add(g.id)) throw new SecurityException("Duplicate group");
            JSONObject members = item.getJSONObject("members"); Iterator<String> keys = members.keys();
            while (keys.hasNext()) { String key = keys.next(); String encoded = members.getString(key);
                if (!Identity.Public.decode(Protocol.un64(encoded)).fingerprint().equals(key)) throw new SecurityException("Invalid membership"); g.members.put(key, encoded); }
            if (!g.members.containsKey(g.owner)) throw new SecurityException("Missing group owner");
            g.rosterRevision=item.optLong("rosterRevision",0);g.roster=item.optString("roster","");
            JSONArray blocked=item.optJSONArray("blocked");if(blocked!=null)for(int j=0;j<blocked.length();j++)g.blocked.add(blocked.getString(j));
            JSONObject status=item.optJSONObject("memberStatus");if(status!=null)for(String member:g.members.keySet())g.memberStatus.put(member,status.optString(member,"Member"));
            JSONObject names=item.optJSONObject("memberNames");
            if(names!=null) for(String id:g.members.keySet()) {
                String name=names.optString(id,""); if(!name.isEmpty() && name.length()<=40)g.memberNames.put(id,name);
            }
            JSONArray seen = item.getJSONArray("seen"); if (seen.length()>100000) throw new SecurityException("Replay log too large");
            for (int j=0;j<seen.length();j++) g.seen.add(seen.getString(j));
            groups.add(g);
        }
        JSONArray messages=root.optJSONArray("history");
        if(messages!=null){if(messages.length()>200)throw new SecurityException("Message history too large");for(int i=0;i<messages.length();i++)history.add(MessageRecord.read(messages.getJSONObject(i)));}
        JSONObject savedRoutes=root.optJSONObject("routes");
        if(savedRoutes!=null){if(savedRoutes.length()>1000)throw new SecurityException("Too many saved routes");for(Iterator<String> k=savedRoutes.keys();k.hasNext();){String key=k.next();routes.put(key,savedRoutes.getString(key));}}
        defaultRoute=root.optString("defaultRoute","");if(defaultRoute.length()>16)defaultRoute="";
        relay=root.optString("relay","");if(relay.length()>600)relay="";relay2=root.optString("relay2","");if(relay2.length()>600)relay2="";
        JSONObject peers=root.optJSONObject("relayPeers");
        if(peers!=null){if(peers.length()>5000)throw new SecurityException("Too many relay peers");for(Iterator<String> k=peers.keys();k.hasNext();){String fp=k.next();relayPeers.put(fp,peers.getString(fp));}}
        JSONArray told=root.optJSONArray("relayTold");
        if(told!=null){if(told.length()>20000)throw new SecurityException("Too many relay notes");for(int i=0;i<told.length();i++)relayTold.add(told.getString(i));}
    }
    public synchronized void save() throws Exception {
        live();
        if (groups.size()>30) throw new IllegalArgumentException("Maximum 30 groups");
        if(legacy){write(legacyRoot);return;}
        JSONArray list = new JSONArray();
        for (Protocol.Group g : groups) {
            JSONObject item = new JSONObject(); item.put("id",g.id); item.put("name",g.name); item.put("seed",Protocol.b64(g.seed)); item.put("expires",g.expires); item.put("owner",g.owner);
            JSONObject members = new JSONObject(); for (Map.Entry<String,String> m:g.members.entrySet()) members.put(m.getKey(),m.getValue());
            item.put("members",members); item.put("seen",new JSONArray(new ArrayList<>(g.seen))); list.put(item);
            JSONObject names=new JSONObject(); for(Map.Entry<String,String> m:g.memberNames.entrySet())names.put(m.getKey(),m.getValue());
            item.put("memberNames",names);
            item.put("rosterRevision",g.rosterRevision);item.put("roster",g.roster);item.put("blocked",new JSONArray(new ArrayList<>(g.blocked)));item.put("memberStatus",new JSONObject(g.memberStatus));
        }
        JSONObject root = new JSONObject(); root.put("version",3); root.put("groups",list);
        if(identity!=null){byte[] id=identity.encodePrivate();try{root.put("identity",Protocol.b64(id));}finally{Arrays.fill(id,(byte)0);}}
        root.put("keyPools",Protocol.b64(pools.encode()));
        root.put("deviceName",deviceName); root.put("setupCompleted",setupCompleted);
        root.put("personalGroupId",personalGroupId); root.put("setupCapturedAt",setupCapturedAt);
        if(invitationCache.size()>JoiningFlow.MAX_PENDING)throw new SecurityException("Too many saved invitations");
        JSONObject invitations=new JSONObject();for(Map.Entry<String,JoiningFlow.Invitation> entry:invitationCache.entrySet()){JoiningFlow.Invitation item=entry.getValue();JSONObject value=new JSONObject();value.put("request",item.request);value.put("group",item.group);value.put("member",item.member);value.put("packet",item.packet);value.put("expires",item.expires);value.put("revision",item.revision);invitations.put(entry.getKey(),value);}root.put("invitationCache",invitations);
        root.put("joiningRequest",joiningRequest);root.put("joiningKey",joiningKey);root.put("pairingUsed",new JSONArray(new ArrayList<>(pairingUsed)));root.put("joinPhrasesUsed",new JSONObject(joinPhrasesUsed));root.put("pendingInvites",new JSONObject(pendingInvites));
        JSONArray messages=new JSONArray();for(MessageRecord message:history)messages.put(message.json());root.put("history",messages);
        root.put("routes",new JSONObject(routes));root.put("defaultRoute",defaultRoute);root.put("relay",relay);root.put("relay2",relay2);root.put("relayPeers",new JSONObject(relayPeers));JSONArray told=new JSONArray();for(String t:relayTold)told.put(t);root.put("relayTold",told);
        write(root);
    }
    private void write(JSONObject root) throws Exception {
        byte[] clear = root.toString().getBytes(StandardCharsets.UTF_8);
        if(clear.length + 29 > 24000000) { Arrays.fill(clear,(byte)0); throw new SecurityException("Vault capacity reached. Create a fresh installation or delete old groups after preserving access on another device."); }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE,master==null?storageKey():new javax.crypto.spec.SecretKeySpec(master,"AES"));
        cipher.updateAAD((master==null?"QuietKey-vault-v1":"Enigma-vault-v2").getBytes(StandardCharsets.UTF_8));
        byte[] encrypted;
        try { encrypted = cipher.doFinal(clear); } finally { Arrays.fill(clear,(byte)0); }
        ByteArrayOutputStream packetStream = new ByteArrayOutputStream(); packetStream.write(master==null?1:2); packetStream.write(cipher.getIV()); packetStream.write(encrypted);
        byte[] packet = packetStream.toByteArray();
        FileOutputStream stream = null;
        try { stream = file.startWrite(); stream.write(packet); stream.getFD().sync(); file.finishWrite(stream);
            if(!Arrays.equals(packet,file.readFully())) throw new IOException("Vault commit verification failed"); }
        catch (Exception e) { if (stream != null) file.failWrite(stream); throw e; }
    }
}
