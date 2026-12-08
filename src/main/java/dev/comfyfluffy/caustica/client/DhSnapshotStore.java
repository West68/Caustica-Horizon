package dev.comfyfluffy.caustica.client;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiPredicate;
/**
 * Per-client-level namespaces. Values must not retain the level or DH section strongly.
 *
 * <p>The store is capped. Distant Horizons keeps its own client-side cache of sections, so its sections stay
 * strongly reachable long after the player has walked away and our unload hook never fires for them. An
 * uncapped store therefore grows with every chunk ever seen: measured 8 GiB of Java heap after ~40 minutes of
 * travel, which turned every frame into GC work and dropped the game to 1 FPS. Oldest entries are dropped over
 * the cap and simply captured again when the player returns, which costs one section instead of the session.
 */
final class DhSnapshotStore<T> {
    private record Entry<T>(WeakReference<Object> owner,T value,long seq) {}
    /** Ceiling per level; 0 or negative disables the cap. Override with -Dcaustica.rt.dhSnapshotCap=N. */
    private static final int MAX_ENTRIES=Integer.getInteger("caustica.rt.dhSnapshotCap",6144);
    private final Map<Object,ConcurrentHashMap<Long,Entry<T>>> worlds=new WeakHashMap<>();
    private final AtomicLong seq=new AtomicLong();
    private synchronized ConcurrentHashMap<Long,Entry<T>> world(Object level,boolean create) {
        if(level==null)return null;
        return create?worlds.computeIfAbsent(level,k->new ConcurrentHashMap<>()):worlds.get(level);
    }
    T get(Object level,long pos){var m=world(level,false);var e=m==null?null:m.get(pos);return e==null?null:e.value;}
    void put(Object level,long pos,Object owner,T value){
        ConcurrentHashMap<Long,Entry<T>> m=world(level,true);
        if(m==null)return;
        m.put(pos,new Entry<>(new WeakReference<>(owner),value,seq.incrementAndGet()));
        if(MAX_ENTRIES>0&&m.size()>MAX_ENTRIES)prune(m);
    }
    /** Drop the least recently captured entries down to the ceiling; they are re-captured if they come back. */
    private static <T> void prune(ConcurrentHashMap<Long,Entry<T>> m){
        int excess=m.size()-MAX_ENTRIES;
        if(excess<=0)return;
        List<Map.Entry<Long,Entry<T>>> all=new ArrayList<>(m.size());
        for(Map.Entry<Long,Entry<T>> e:m.entrySet()){
            Object owner=e.getValue().owner().get();
            if(owner==null)m.remove(e.getKey(),e.getValue()); // dead section: free it first
            else all.add(e);
        }
        excess=m.size()-MAX_ENTRIES;
        if(excess<=0)return;
        all.sort(Comparator.comparingLong(e->e.getValue().seq()));
        for(int i=0;i<excess&&i<all.size();i++)m.remove(all.get(i).getKey(),all.get(i).getValue());
    }
    void remove(long pos,Object owner){List<ConcurrentHashMap<Long,Entry<T>>> maps;synchronized(this){maps=new ArrayList<>(worlds.values());}
        for(var m:maps){var e=m.get(pos);if(e!=null&&e.owner.get()==owner)m.remove(pos,e);}
    }
    List<T> values(Object level,BiPredicate<Object,T> enabled){var out=new ArrayList<T>();var m=world(level,false);if(m==null)return out;
        m.forEach((pos,e)->{var owner=e.owner.get();if(owner==null)m.remove(pos,e);else if(enabled.test(owner,e.value))out.add(e.value);});return out;
    }
    int count(Object level){var m=world(level,false);return m==null?0:m.size();}
    synchronized void clear(){worlds.clear();}
}
