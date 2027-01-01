package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Session-only task handoff ordering. No configuration, Android or UI dependencies. */
final class TaskHandoff {
    static final class Task {
        final int id,display,user;
        final Object token;
        Task(int id,int display,int user,Object token){this.id=id;this.display=display;this.user=user;this.token=token;}
    }
    interface Backend {
        List<Task> snapshot() throws Exception;
        void hide(List<Task> tasks) throws Exception;
        void moveToMain(Task task) throws Exception;
        void restoreBehind(List<Task> tasks) throws Exception;
    }
    interface ForegroundBackend {
        List<Task> snapshot() throws Exception;
        void prepareForForeground(Task task) throws Exception;
        void moveToMain(Task task) throws Exception;
        void bringToFront(Task task) throws Exception;
    }
    static final class ForegroundResult {
        final Task task;
        final boolean movedToMain;
        final boolean broughtToFront;
        final Throwable failure;

        private ForegroundResult(Task task,boolean movedToMain,boolean broughtToFront,Throwable failure){
            this.task=task;
            this.movedToMain=movedToMain;
            this.broughtToFront=broughtToFront;
            this.failure=failure;
        }
        static ForegroundResult notFound(){return new ForegroundResult(null,false,false,null);}
        static ForegroundResult movedAndFront(Task task){return new ForegroundResult(task,true,true,null);}
        static ForegroundResult movedButFrontFailed(Task task,Throwable failure){
            return new ForegroundResult(task,true,false,failure);
        }
    }
    static ForegroundResult handoffToMainForeground(int displayId,int expectedUserId,int expectedTaskId,
            Object expectedToken,ForegroundBackend backend)throws Exception{
        if(displayId<=0||expectedUserId<0||backend==null)return ForegroundResult.notFound();
        boolean hasExpectedId=expectedTaskId>=0;
        boolean hasExpectedToken=expectedToken!=null;
        if(hasExpectedId!=hasExpectedToken)return ForegroundResult.notFound();
        boolean requireExact=hasExpectedId;
        Task exact=null;
        Task single=null;
        boolean ambiguous=false;
        for(Task task:backend.snapshot()){
            if(task==null||task.display!=displayId||task.user!=expectedUserId
                    ||task.id<0||task.token==null)continue;
            if(requireExact){
                if(task.id==expectedTaskId&&Objects.equals(task.token,expectedToken)){
                    exact=task;
                    break;
                }
                continue;
            }
            if(single!=null)ambiguous=true;
            single=task;
        }
        Task selected=requireExact?exact:(ambiguous?null:single);
        if(selected==null)return ForegroundResult.notFound();
        backend.prepareForForeground(selected);
        backend.moveToMain(selected);
        try{
            backend.bringToFront(selected);
            return ForegroundResult.movedAndFront(selected);
        }catch(Exception|LinkageError failure){
            // Once moveToMain returns, the move has been submitted; return the verified original
            // identity even if post-move verification or bring-to-front fails so reclaim stays intact.
            return ForegroundResult.movedButFrontFailed(selected,failure);
        }
    }
    static void returnBehind(Map<Integer,Integer> ownedDisplays,Backend backend)throws Exception{
        List<Task> selected=new ArrayList<>();
        for(Task task:backend.snapshot()){
            Integer owner=ownedDisplays.get(task.display);
            if(task.display>0&&owner!=null&&owner==task.user&&task.id>=0&&task.token!=null)selected.add(task);
        }
        transferBehind(selected,backend);
    }
    static void returnVerifiedTasksBehind(List<Task> verifiedTasks,Backend backend)throws Exception{
        if(verifiedTasks==null||verifiedTasks.isEmpty())return;
        List<Task> selected=new ArrayList<>();
        for(Task live:backend.snapshot()){
            if(live.display<=0||live.id<0||live.token==null)continue;
            for(Task expected:verifiedTasks){
                if(expected!=null&&live.id==expected.id&&live.display==expected.display
                        &&live.user==expected.user&&Objects.equals(live.token,expected.token)){
                    selected.add(live);
                    break;
                }
            }
        }
        transferBehind(selected,backend);
    }
    private static void transferBehind(List<Task> selected,Backend backend)throws Exception{
        if(selected.isEmpty())return;
        Throwable failure=null;
        try{
            backend.hide(selected);
            for(Task task:selected)backend.moveToMain(task);
        }catch(Exception|LinkageError e){failure=e;throw e;}
        finally{
            // Also undo a partially applied hide or a failed transfer. Never strand hidden apps.
            try{backend.restoreBehind(selected);}
            catch(Exception|LinkageError e){
                if(failure==null)throw e;
                if(failure!=e)failure.addSuppressed(e);
            }
        }
    }
}
