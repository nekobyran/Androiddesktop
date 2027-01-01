package cn.paperfly.workbench;

final class MemorySamplingPolicy {
    enum Trigger {OPEN,CHANGED,COMPLETE,LOAD_BUSY}
    static final long NONE=-1;
    private boolean showing,stopped,ending;

    void update(boolean showing,boolean stopped,boolean ending) {
        this.showing=showing;this.stopped=stopped;this.ending=ending;
    }

    void update(boolean summaryShowing,boolean detailShowing,boolean stopped,boolean ending) {
        update(summaryShowing||detailShowing,stopped,ending);
    }

    boolean active() {return showing&&!stopped&&!ending;}

    long delay(Trigger trigger,boolean changed) {
        if(!active())return NONE;
        switch(trigger) {
            case OPEN:return 0;
            case CHANGED:return 1200;
            case COMPLETE:return changed?1200:15000;
            case LOAD_BUSY:return 1500;
            default:throw new AssertionError(trigger);
        }
    }
}
