package app.quietkey;

import java.util.*;

/**
 * Message list logic with no Android dependency: groups encrypted history into conversations and
 * decides what Enigma may preview in-app. Typed messages travel as a small .enigma package named
 * {@link #TEXT_NAME}; Send as text carries the same package as pasteable text.
 *
 * 2.0.0 conversations: a message sent to everyone in a group belongs to that group's group chat;
 * any other message belongs to the conversation with exactly the people it involves (sender and
 * signed recipients, minus this device): one person is a direct chat, several a small chat. How a
 * message travelled (relay, Signal, email, file) never changes where it appears.
 */
public final class Inbox {
    public static final String TEXT_NAME="message.txt",TEXT_MIME="text/plain";
    public static final int OTHER=0,TEXT=1,IMAGE=2;
    public static final long TEXT_PREVIEW=1024L*1024,IMAGE_PREVIEW=25L*1024*1024;
    /** Conversation key of a group chat. Other keys are the sorted fingerprints of the other people, comma-separated. */
    public static final String EVERYONE="*";
    private Inbox(){}

    public static final class Chat {
        public final String group,key;public final boolean everyone;public final List<String> people;public final List<MessageRecord> items=new ArrayList<>();
        Chat(String group,String key){this.group=group;this.key=key;everyone=EVERYONE.equals(key);people=people(key);}
        public MessageRecord last(){return items.get(items.size()-1);}
        public boolean direct(){return !everyone&&people.size()==1;}
    }
    /** The conversation a message belongs to, as seen by the device {@code me}. */
    public static String key(MessageRecord r,String me){
        if(r.everyone)return EVERYONE;
        TreeSet<String> people=new TreeSet<>(r.to);if(!r.outgoing)people.add(r.sender);people.remove(me);
        return String.join(",",people);
    }
    /** The conversation key for chosen people (or the group chat when {@code everyone}). */
    public static String key(Collection<String> people,boolean everyone){return everyone?EVERYONE:String.join(",",new TreeSet<>(people));}
    public static List<String> people(String key){if(key==null||key.isEmpty()||EVERYONE.equals(key))return Collections.emptyList();return Collections.unmodifiableList(Arrays.asList(key.split(",")));}
    /** Conversations newest first; items inside each oldest first. */
    public static List<Chat> chats(List<MessageRecord> history,String me){
        LinkedHashMap<String,Chat> chats=new LinkedHashMap<>();
        for(MessageRecord r:sorted(history)){String key=key(r,me);if(key.isEmpty())continue;Chat c=chats.computeIfAbsent(r.group+"\n"+key,k->new Chat(r.group,key));c.items.add(r);}
        List<Chat> out=new ArrayList<>(chats.values());out.sort((x,y)->Long.compare(y.last().createdAt,x.last().createdAt));return out;
    }
    public static List<MessageRecord> thread(List<MessageRecord> history,String group,String key,String me){
        List<MessageRecord> out=new ArrayList<>();for(MessageRecord r:sorted(history))if(r.group.equals(group)&&key(r,me).equals(key))out.add(r);return out;
    }
    public static boolean mentions(MessageRecord r,String me){return r.mentions.contains(me);}

    /** A typed message with its @mentions: placeholders become "@name", with each name's range and fingerprint for highlighting. */
    public static final class Shown {
        public final String text;public final List<int[]> ranges=new ArrayList<>();public final List<String> who=new ArrayList<>();
        Shown(String text){this.text=text;}
    }
    public interface Names{String name(String fingerprint);}
    /** Each placeholder is shown as "@" + this reader's own name for that member; extra placeholders show as "@?". */
    public static Shown show(String body,List<String> mentions,Names names){
        StringBuilder b=new StringBuilder();List<int[]> ranges=new ArrayList<>();List<String> who=new ArrayList<>();int next=0;
        for(int i=0;i<body.length();i++){char c=body.charAt(i);
            if(c!=SealedProtocol.MENTION){b.append(c);continue;}
            String fp=next<mentions.size()?mentions.get(next):null;next++;String label="@"+(fp==null?"?":names.name(fp));
            ranges.add(new int[]{b.length(),b.length()+label.length()});who.add(fp);b.append(label);}
        Shown s=new Shown(b.toString());s.ranges.addAll(ranges);s.who.addAll(who);return s;
    }
    /** The reverse, when sending: each chosen mention range (in order, not overlapping) becomes one placeholder. */
    public static String encode(String text,List<int[]> ranges){
        StringBuilder b=new StringBuilder();int at=0;
        for(int[] r:ranges){if(r[0]<at||r[1]<=r[0]||r[1]>text.length())throw new IllegalArgumentException("Mentions overlap");b.append(text,at,r[0]).append(SealedProtocol.MENTION);at=r[1];}
        return b.append(text.substring(at)).toString();
    }
    private static List<MessageRecord> sorted(List<MessageRecord> history){List<MessageRecord> out=new ArrayList<>(history);out.sort(Comparator.comparingLong(r->r.createdAt));return out;}
    public static boolean typed(String name,String mime){return TEXT_NAME.equals(name)&&TEXT_MIME.equals(mime);}
    public static String label(MessageRecord r){String base=TEXT_NAME.equals(r.name)&&TEXT_MIME.equals(r.mime)?"Message":r.name;return r.kind.equals("once")?base+" (view once)":base;}
    /** Only bounded images and text are opened in-app; everything else is offered as Save to device. */
    public static int preview(String mime,String name,long size){
        String m=mime==null?"":mime.toLowerCase(Locale.ROOT),n=name==null?"":name.toLowerCase(Locale.ROOT);
        if(size<=IMAGE_PREVIEW&&(m.equals("image/jpeg")||m.equals("image/png")||m.equals("image/webp")||m.equals("image/gif")||m.equals("image/bmp")||m.equals("image/heic")||m.equals("image/heif")))return IMAGE;
        if(size<=TEXT_PREVIEW&&(m.startsWith("text/")||n.endsWith(".txt")||n.endsWith(".md")||n.endsWith(".csv")||n.endsWith(".log")))return TEXT;
        return OTHER;
    }
}
