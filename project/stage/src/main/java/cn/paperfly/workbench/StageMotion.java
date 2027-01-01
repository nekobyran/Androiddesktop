package cn.paperfly.workbench;

/** Analytic critically damped motion. Retargeting retains position and velocity. */
final class StageMotion {
    private static final double OMEGA=26;

    /** Shared by all window components in the same animation frame. */
    static final class Frame {
        private double dt,decay=1;
        void prepare(double seconds){
            double next=clamp(seconds);
            if(dt==next)return;
            dt=next;
            decay=Math.exp(-OMEGA*dt);
        }
    }

    double value,velocity,target;
    StageMotion(double value){snap(value);}
    void snap(double value){this.value=value;target=value;velocity=0;}
    /** Exchange occupants without moving either slot or restarting a moving layout. */
    void swapWith(StageMotion other){
        double position=value,speed=velocity,goal=target;
        value=other.value;velocity=other.velocity;target=other.target;
        other.value=position;other.velocity=speed;other.target=goal;
    }
    void target(double value){target=value;}
    boolean moving(){return value!=target||velocity!=0;}
    private static double clamp(double seconds){return Math.max(0,Math.min(.05,seconds));}
    boolean step(Frame frame){return moving()&&advance(frame.dt,frame.decay);}
    boolean step(double seconds){
        if(!moving())return false;
        double dt=clamp(seconds);
        return advance(dt,Math.exp(-OMEGA*dt));
    }
    private boolean advance(double dt,double decay){
        double error=value-target,temp=(velocity+OMEGA*error)*dt;
        value=target+(error+temp)*decay;velocity=(velocity-OMEGA*temp)*decay;
        if(Math.abs(value-target)<.2&&Math.abs(velocity)<3){value=target;velocity=0;return false;}
        return true;
    }
}
