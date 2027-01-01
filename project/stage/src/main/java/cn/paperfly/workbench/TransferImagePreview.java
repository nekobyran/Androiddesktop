package cn.paperfly.workbench;

/** One capture per long press. A thumbnail is provisional until its original has been saved. */
final class TransferImagePreview<T> {
    private enum State { IDLE, PENDING, SAVED, FAILED }

    private State state = State.IDLE;
    private int generation;
    private T thumbnail;
    private Runnable listener;

    void begin(int generation) {
        clear();
        this.generation = generation;
        state = State.PENDING;
    }

    void clear() {
        state = State.IDLE;
        thumbnail = null;
        listener = null;
    }

    boolean pending() { return state == State.PENDING; }
    boolean failed() { return state == State.FAILED; }
    T thumbnail() { return thumbnail; }

    boolean needsSummary(TransferPolicy.State gesture) {
        return state == State.SAVED && thumbnail == null
                && (gesture == TransferPolicy.State.GRAB_READY || gesture == TransferPolicy.State.DRAGGING);
    }

    // One selection box can watch both early availability and a later failure.
    void observe(Runnable listener) {
        if (pending()) this.listener = listener;
    }

    boolean publish(int generation, T thumbnail) {
        if (!pending() || generation != this.generation) return false;
        this.thumbnail = thumbnail;
        if (listener != null) listener.run();
        return true;
    }

    boolean finish(int generation, boolean saved) {
        if (!pending() || generation != this.generation) return false;
        state = saved ? State.SAVED : State.FAILED;
        if (!saved) thumbnail = null;
        Runnable notify = listener;
        listener = null;
        if (notify != null && thumbnail == null) notify.run();
        return true;
    }
}
