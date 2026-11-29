package app.quietkey;

import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * One message in a conversation, persisted inside the encrypted vault (0.7.0, decision 1):
 * - kind "file": the readable content, encrypted under the vault key, in files/history/{payload};
 * - kind "once": a view-once message; nothing readable is kept.
 * Outgoing records also name the .enigma package kept for Share again ({@link #packet}).
 *
 * 2.0.0: one record per message (not per recipient). {@link #to} is the signed recipient list,
 * {@link #everyone} marks a group-chat message, {@link #mentions} lists who was @mentioned and
 * {@link #route} says how it travelled. These decide which conversation it belongs to
 * ({@link Inbox#key}). Records written by earlier versions read as one-recipient messages.
 *
 * 2.0.1: {@link #confirmed} is false for an outgoing message handed to another app until the owner
 * says it went (Enigma can't see inside Signal or email). Older records read as confirmed.
 */
public final class MessageRecord {
    /** How a message travelled. Outgoing: how it was handed over. Incoming: how it reached this phone. */
    public static final String ROUTE_SHARE="share",ROUTE_SIGNAL="signal",ROUTE_EMAIL="email",ROUTE_TEXT="text",ROUTE_FILE="file";
    public final String id,group,sender,recipient,kind,payload,name,mime,packet,route;
    public final long createdAt,expiresAt;
    public final boolean outgoing,reduced,everyone,confirmed;
    public final List<String> to,mentions;
    public MessageRecord(String id,String group,String sender,String recipient,String kind,String payload,String name,String mime,String packet,long created,long expires,boolean outgoing,boolean reduced){
        this(id,group,sender,Collections.singletonList(recipient),kind,payload,name,mime,packet,created,expires,outgoing,reduced,false,null,"");
    }
    public MessageRecord(String id,String group,String sender,List<String> to,String kind,String payload,String name,String mime,String packet,long created,long expires,boolean outgoing,boolean reduced,boolean everyone,List<String> mentions,String route){
        this(id,group,sender,to,kind,payload,name,mime,packet,created,expires,outgoing,reduced,everyone,mentions,route,true);
    }
    public MessageRecord(String id,String group,String sender,List<String> to,String kind,String payload,String name,String mime,String packet,long created,long expires,boolean outgoing,boolean reduced,boolean everyone,List<String> mentions,String route,boolean confirmed){
        if(to==null||to.isEmpty())throw new SecurityException("Invalid message history");
        this.id=id;this.group=group;this.sender=sender;this.to=Collections.unmodifiableList(new ArrayList<>(to));this.recipient=this.to.get(0);this.kind=kind;this.payload=payload;this.name=name;this.mime=mime==null?"":mime;this.packet=packet==null?"":packet;
        createdAt=created;expiresAt=expires;this.outgoing=outgoing;this.reduced=reduced;this.everyone=everyone;this.mentions=Collections.unmodifiableList(mentions==null?new ArrayList<>():new ArrayList<>(mentions));this.route=route==null?"":route;this.confirmed=confirmed;
    }
    /** The same message with a different route (a sent message shared again another way). */
    public MessageRecord withRoute(String newRoute){return with(newRoute,confirmed);}
    /** The same message with a route and whether the owner confirmed it went. */
    public MessageRecord with(String newRoute,boolean isConfirmed){return new MessageRecord(id,group,sender,to,kind,payload,name,mime,packet,createdAt,expiresAt,outgoing,reduced,everyone,mentions,newRoute,isConfirmed);}
    JSONObject json()throws Exception {
        JSONObject j=new JSONObject();j.put("id",id);j.put("group",group);j.put("sender",sender);j.put("recipient",recipient);j.put("kind",kind);j.put("payload",payload);j.put("name",name);j.put("mime",mime);j.put("packet",packet);
        j.put("created",createdAt);j.put("expires",expiresAt);j.put("outgoing",outgoing);j.put("reduced",reduced);
        JSONArray t=new JSONArray();for(String r:to)t.put(r);j.put("to",t);j.put("everyone",everyone);JSONArray m=new JSONArray();for(String r:mentions)m.put(r);j.put("mentions",m);j.put("route",route);j.put("confirmed",confirmed);return j;
    }
    static MessageRecord read(JSONObject j)throws Exception{
        String kind=j.getString("kind"),payload=j.getString("payload"),packet=j.optString("packet","");
        boolean valid=kind.equals("file")?payload.matches("[0-9a-f-]{36}\\.plain"):kind.equals("once")&&payload.isEmpty();
        if(!valid||!(packet.isEmpty()||packet.matches("[A-Za-z0-9_-]{22}\\.enigma")))throw new SecurityException("Invalid message history");
        List<String> to=strings(j.optJSONArray("to"));if(to.isEmpty())to.add(j.getString("recipient"));
        return new MessageRecord(j.getString("id"),j.getString("group"),j.getString("sender"),to,kind,payload,j.getString("name"),j.optString("mime",""),packet,j.getLong("created"),j.getLong("expires"),j.getBoolean("outgoing"),j.optBoolean("reduced",false),
            j.optBoolean("everyone",false),strings(j.optJSONArray("mentions")),j.optString("route",""),j.optBoolean("confirmed",true));
    }
    private static List<String> strings(JSONArray a)throws Exception{List<String> out=new ArrayList<>();if(a!=null){if(a.length()>SealedProtocol.MAX_RECIPIENTS)throw new SecurityException("Invalid message history");for(int i=0;i<a.length();i++)out.add(a.getString(i));}return out;}
}
