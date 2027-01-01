package cn.paperfly.workbench;

import cn.paperfly.workbench.model.*;
import java.util.*;

/** Session-only window bindings and card-level commands. No Android or rendering dependencies. */
final class CardSession {
    private WorkspaceDraft draft;
    private final Map<Integer,String> bindings=new LinkedHashMap<>();
    private WorkspaceDefinition cached;
    private int revision,cachedRevision=-1;
    private static final class WindowSlot {
        final int id;
        int slot=-1,representative;
        WindowSlot(int id){this.id=id;}
    }
    private final Map<String,WindowSlot> windowSlots=new LinkedHashMap<>();
    private final List<WorkspaceCard> activeCache=new ArrayList<>();
    /** The selected position survives a whole-card switch, but not a different group under the same ID. */
    private record DirectedPane(int index,List<AppTarget> members) {
        String windowId(){return members.get(index).id;}
    }
    private final Map<String,DirectedPane> directedPanes=new HashMap<>();
    private int primaryId=-1;
    private void ensure(){
        WorkspaceDefinition value=draft==null?null:draft.snapshot();if(value==cached&&revision==cachedRevision)return;
        if(revision!=cachedRevision){
            windowSlots.clear();
            for(Map.Entry<Integer,String> entry:bindings.entrySet())
                windowSlots.putIfAbsent(entry.getValue(),new WindowSlot(entry.getKey()));
            cachedRevision=revision;
        }else{
            for(WindowSlot window:windowSlots.values())window.slot=-1;
        }
        cached=value;activeCache.clear();primaryId=-1;
        if(value==null)return;
        for(WorkspaceCard card:value.cards){
            WindowSlot first=null;
            for(AppTarget app:card.apps){
                WindowSlot window=windowSlots.get(app.id);
                if(window==null)continue;
                if(first==null)first=window;
                window.slot=activeCache.size();
                window.representative=first.id;
            }
            if(first!=null)activeCache.add(card);
        }
        if(!directedPanes.isEmpty())directedPanes.entrySet().removeIf(entry->{
            DirectedPane pane=entry.getValue();
            WindowSlot target=windowSlots.get(pane.windowId());
            if(target==null||target.slot<0)return true;
            WorkspaceCard card=activeCache.get(target.slot);
            return card.freeform||!entry.getKey().equals(card.id)||!pane.members.equals(card.apps);
        });
        if(activeCache.isEmpty())return;
        WindowSlot focused=windowSlots.get(activeCache.get(0).focusedWindowId);
        if(focused!=null)primaryId=focused.id;
        // Missing focus falls back in binding order. The rail representative uses card order.
        else for(WindowSlot window:windowSlots.values())if(window.slot==0){primaryId=window.id;break;}
    }
    void bind(WorkspaceDraft draft){this.draft=draft;bindings.clear();directedPanes.clear();revision++;}
    void add(int id,String component){bindings.put(id,component.contains("/")?new AppTarget(component).id:component);revision++;}
    void add(int id,AppTarget target){bindings.put(id,target.id);revision++;}
    WorkspaceCard card(int id){int slot=slotOf(id);return slot<0?null:activeCache.get(slot);}
    private List<WorkspaceCard> active(){ensure();return activeCache;}
    int size(){return active().size();}
    List<String> activeCardIds(){
        List<String> ids=new ArrayList<>();
        for(WorkspaceCard card:active())ids.add(card.id);
        return ids;
    }
    private WindowSlot window(int id){ensure();return windowSlots.get(bindings.get(id));}
    int slotOf(int id){WindowSlot window=window(id);return window==null?-1:window.slot;}
    boolean primaryCard(int id){return slotOf(id)==0;}
    int representative(int id){
        WindowSlot window=window(id);
        return window==null||window.slot<0?-1:window.representative;
    }
    int primary(){ensure();return primaryId;}
    /** Keep the saved alias and window ID. A clone with the same package belongs to another user. */
    AppTarget entryMember(AppTarget incoming){
        AppTarget fallback=null;
        for(WorkspaceCard card:draft.snapshot().cards)for(AppTarget member:card.apps){
            if(member.userId!=incoming.userId||!member.packageName.equals(incoming.packageName))continue;
            if(!member.additionalInstance())return member;
            if(fallback==null)fallback=member;
        }
        return fallback!=null?fallback:incoming;
    }
    /** Choose the first card before any surfaces or lazy-load requests are created. */
    void preparePrimary(AppTarget incoming){
        AppTarget member=entryMember(incoming);
        draft.addInstance(member);
        for(WorkspaceCard card:draft.snapshot().cards)if(card.apps.contains(member)){
            select(card,member.id);
            return;
        }
    }
    boolean select(int id){
        WorkspaceCard card=card(id);if(card==null)return false;
        return select(card,bindings.get(id));
    }
    private boolean select(WorkspaceCard card,String selected){
        WorkspaceDefinition current=draft.snapshot();
        boolean focusChanged=!card.focusedWindowId.equals(selected);
        // A missing card may precede the first active slot in the draft.
        if(!focusChanged&&current.cards.get(0)==card)return false;
        List<WorkspaceCard> cards=new ArrayList<>(current.cards);int from=cards.indexOf(card);
        if(focusChanged)cards.set(from,card.withFocus(selected));
        if(from!=0)Collections.swap(cards,0,from);
        draft.replace(current.withCards(cards));return true;
    }
    void remove(int id){String component=bindings.remove(id);revision++;if(component!=null)draft.removeWindow(component);}
    boolean toggleDirectedSwitch(int memberId){
        WorkspaceCard main=card(memberId);
        if(main==null||!primaryCard(memberId)||main.apps.size()<2||main.freeform)return false;
        for(int i=0;i<main.apps.size();i++){
            WindowSlot member=windowSlots.get(main.apps.get(i).id);
            if(member==null||member.id!=memberId)continue;
            DirectedPane pane=directedPanes.get(main.id);
            if(pane!=null&&pane.index==i)directedPanes.remove(main.id);
            else directedPanes.put(main.id,new DirectedPane(i,main.apps));
            return true;
        }
        return false;
    }
    int directedTarget(int memberId){
        if(directedPanes.isEmpty())return -1;
        WorkspaceCard card=card(memberId);
        DirectedPane pane=card==null?null:directedPanes.get(card.id);
        return pane==null?-1:windowSlots.get(pane.windowId()).id;
    }
    /** Recheck both sides after the rail app wakes. Keep the bindings and card order intact. */
    boolean exchangeDirected(int incomingId,int expectedTargetId){
        if(expectedTargetId<0||!primaryCard(expectedTargetId)||directedTarget(expectedTargetId)!=expectedTargetId
                ||slotOf(incomingId)<=0||representative(incomingId)!=incomingId)return false;
        WorkspaceCard main=card(expectedTargetId),side=card(incomingId);
        if(side.apps.size()!=1)return false;
        int index=directedPanes.get(main.id).index;
        AppTarget outgoing=main.apps.get(index),incoming=side.apps.get(0);
        WorkspaceCard updated=replaceMember(main,outgoing.id,incoming,incoming.id);
        WorkspaceDefinition current=draft.snapshot();
        List<WorkspaceCard> cards=new ArrayList<>(current.cards);
        cards.set(cards.indexOf(main),updated);
        cards.set(cards.indexOf(side),replaceMember(side,incoming.id,outgoing,outgoing.id));
        draft.replace(current.withCards(cards));
        directedPanes.put(main.id,new DirectedPane(index,updated.apps));
        return true;
    }
    boolean canReplaceWindow(int previous,AppTarget target){
        if(card(previous)==null)return false;
        for(WorkspaceCard other:draft.snapshot().cards)for(AppTarget app:other.apps){
            if(app.id.equals(target.id)||app.userId==target.userId&&app.packageName.equals(target.packageName))return false;
        }
        return true;
    }
    /** Replace just one member, including its layout keys, in the current draft. */
    boolean replaceWindow(int previous,int incoming,AppTarget target){
        if(bindings.containsKey(incoming)||!canReplaceWindow(previous,target))return false;
        WorkspaceCard card=card(previous);
        String old=bindings.get(previous);
        String focus=card.focusedWindowId.equals(old)?target.id:card.focusedWindowId;
        replace(card,replaceMember(card,old,target,focus));
        bindings.remove(previous);
        add(incoming,target);
        return true;
    }
    private static WorkspaceCard replaceMember(WorkspaceCard card,String old,AppTarget target,String focus){
        List<AppTarget> apps=new ArrayList<>(card.apps);
        for(int i=0;i<apps.size();i++)if(apps.get(i).id.equals(old)){apps.set(i,target);break;}
        Map<String,Float> weights=new LinkedHashMap<>(card.paneWeights);
        Map<String,WindowPlacement> placements=new LinkedHashMap<>(card.placements);
        weights.put(target.id,weights.remove(old));
        placements.put(target.id,placements.remove(old));
        return new WorkspaceCard(card.id,apps,focus,weights,card.axis,card.freeform,placements);
    }
    boolean moveSide(int id,int delta){
        WorkspaceCard card=card(id);if(card==null||Math.abs(delta)!=1)return false;
        List<WorkspaceCard> cards=new ArrayList<>(draft.snapshot().cards);int from=cards.indexOf(card),to=from+delta;
        if(from<=0||to<=0||to>=cards.size())return false;Collections.swap(cards,from,to);draft.replace(draft.snapshot().withCards(cards));return true;
    }
    /** Rail drag reorder: place a side card at the given active slot, never touching the primary card. */
    boolean moveToSlot(int id,int targetSlot){
        WorkspaceCard card=card(id);if(card==null)return false;
        List<WorkspaceCard> activeCards=active();int from=activeCards.indexOf(card);
        if(from<=0||targetSlot<=0||targetSlot>=activeCards.size()||targetSlot==from)return false;
        WorkspaceCard target=activeCards.get(targetSlot);
        List<WorkspaceCard> cards=new ArrayList<>(draft.snapshot().cards);
        int fromIndex=cards.indexOf(card),toIndex=cards.indexOf(target);
        if(fromIndex<0||toIndex<0)return false;
        cards.remove(fromIndex);cards.add(toIndex,card);
        draft.replace(draft.snapshot().withCards(cards));return true;
    }
    /** Persist parallel tile arrangement by placing visible cards first while keeping hidden/unavailable cards intact. */
    boolean orderCardsFront(List<String> frontCardIds){
        if(draft==null||frontCardIds==null||frontCardIds.isEmpty())return false;
        List<WorkspaceCard> current=draft.snapshot().cards;
        List<WorkspaceCard> remaining=new ArrayList<>(current);
        List<WorkspaceCard> ordered=new ArrayList<>(current.size());
        for(String id:frontCardIds){
            for(int i=0;i<remaining.size();i++){
                if(remaining.get(i).id.equals(id)){ordered.add(remaining.remove(i));break;}
            }
        }
        ordered.addAll(remaining);
        if(ordered.equals(current))return false;
        draft.replace(draft.snapshot().withCards(ordered));
        return true;
    }
    void mergeIntoPrimary(int id){mergeIntoPrimary(id,-1);}
    void mergeIntoPrimary(int id,int insertAt){mergeIntoPrimary(id,insertAt,null);}
    void mergeIntoPrimary(int id,RailSplitDrop side){mergeIntoPrimary(id,-1,side);}
    private void mergeIntoPrimary(int id,int insertAt,RailSplitDrop side){
        WorkspaceCard other=card(id),main=card(primary());if(other==null||main==null||other.id.equals(main.id))return;
        if(main.effectiveFreeform())side=null;
        if(side!=null&&side.before)insertAt=0;
        if(insertAt < -1 || insertAt > main.apps.size())return;
        List<AppTarget> apps=new ArrayList<>(main.apps);
        apps.addAll(insertAt<0?apps.size():insertAt,other.apps);
        List<WorkspaceCard> cards=new ArrayList<>(draft.snapshot().cards);cards.remove(other);
        WorkspaceCard merged=main.withApps(apps,main.focusedWindowId,SplitWeights.join(main.paneWeights,other.paneWeights));
        if(side!=null)merged=merged.withSplit(merged.weights,side.axis);
        cards.set(cards.indexOf(main),merged);
        draft.replace(draft.snapshot().withCards(cards));
    }
    void splitPrimary(){
        WorkspaceCard card=card(primary());if(card==null||card.apps.size()==1)return;
        List<WorkspaceCard> cards=new ArrayList<>(draft.snapshot().cards);int at=cards.indexOf(card);cards.remove(at);
        for(int i=0;i<card.apps.size();i++)cards.add(at+i,WorkspaceCard.single(i==0?card.id:UUID.randomUUID().toString(),card.apps.get(i)));
        draft.replace(draft.snapshot().withCards(cards));
    }
    void splitOptions(float firstWeight,int axis){
        WorkspaceCard card=card(primary());if(card==null)return;List<WorkspaceCard> cards=new ArrayList<>(draft.snapshot().cards);
        cards.set(cards.indexOf(card),card.withSplit(firstWeight,axis));draft.replace(draft.snapshot().withCards(cards));
    }
    void splitOptions(List<Float> weights,int axis){
        WorkspaceCard card=card(primary());if(card!=null)replace(card,card.withSplit(weights,axis));
    }
    boolean swapPrimarySplitMembers(int firstIndex,int secondIndex){
        WorkspaceCard card=card(primary());
        if(card==null||firstIndex<0||secondIndex<0||firstIndex>=card.apps.size()
                ||secondIndex>=card.apps.size()||firstIndex==secondIndex)return false;
        List<AppTarget> reordered=new ArrayList<>(card.apps);
        Collections.swap(reordered,firstIndex,secondIndex);
        List<Float> swappedWeights=new ArrayList<>(card.weights);
        Collections.swap(swappedWeights,firstIndex,secondIndex);
        WorkspaceCard swapped=card.withApps(reordered,card.focusedWindowId,SplitWeights.ordered(reordered,swappedWeights));
        replace(card,swapped);
        DirectedPane pane=directedPanes.get(card.id);
        if(pane!=null)directedPanes.put(card.id,new DirectedPane(pane.index,swapped.apps));
        return true;
    }

    void freeform(int id,boolean value){replace(card(id),card(id).withFreeform(value));}
    void place(int id,WindowPlacement value){WorkspaceCard card=card(id);if(card!=null)replace(card,card.withPlacement(bindings.get(id),value));}
    private void replace(WorkspaceCard before,WorkspaceCard after){
        List<WorkspaceCard> cards=new ArrayList<>(draft.snapshot().cards);int at=cards.indexOf(before);
        if(at>=0){cards.set(at,after);draft.replace(draft.snapshot().withCards(cards));}
    }
    boolean detach(int id){
        WorkspaceCard card=card(id);if(card==null||card.apps.size()<2)return false;
        String component=bindings.get(id);List<AppTarget> apps=new ArrayList<>(card.apps);
        AppTarget target=apps.stream().filter(a->a.id.equals(component)).findFirst().get();apps.remove(target);
        List<WorkspaceCard> cards=new ArrayList<>(draft.snapshot().cards);int at=cards.indexOf(card);
        cards.set(at,card.withApps(apps,card.focusedWindowId.equals(component)?apps.get(0).id:card.focusedWindowId));
        cards.add(at+1,WorkspaceCard.single(UUID.randomUUID().toString(),target).withFreeform(card.freeform));
        draft.replace(draft.snapshot().withCards(cards));return true;
    }
    void moveMember(int id,int targetId){moveMember(id,targetId,-1);}
    void moveMember(int id,int targetId,int insertAt){
        WorkspaceCard source=card(id),target=card(targetId);if(source==null||target==null||source.id.equals(target.id))return;
        if(insertAt < -1 || insertAt > target.apps.size())return;
        String component=bindings.get(id);AppTarget app=source.apps.stream().filter(a->a.id.equals(component)).findFirst().get();
        List<WorkspaceCard> cards=new ArrayList<>(draft.snapshot().cards);List<AppTarget> remaining=new ArrayList<>(source.apps);remaining.remove(app);
        if(remaining.isEmpty())cards.remove(source);else cards.set(cards.indexOf(source),source.withApps(remaining,source.focusedWindowId.equals(component)?remaining.get(0).id:source.focusedWindowId));
        List<AppTarget> joined=new ArrayList<>(target.apps);joined.add(insertAt<0?joined.size():insertAt,app);
        cards.set(cards.indexOf(target),target.withApps(joined,component));
        draft.replace(draft.snapshot().withCards(cards));
    }
    List<Integer> ids(){return new ArrayList<>(bindings.keySet());}
}
