package com.shiroha.mmdskin.renderer.integration.player;

/** Wall-clock visibility, sampled once for both hands and every view of a logical frame. */
public final class HeldItemFade {
    private boolean initialized;
    private long frame, lastTime, started, duration;
    private float from=1, target=1, alpha=1;

    public float sample(long frameId, long nowNanos, boolean hidden, int durationMs) {
        if(initialized && frame==frameId) return alpha;
        long now=initialized?Math.max(lastTime,nowNanos):nowNanos;
        long nextDuration=Math.clamp(durationMs,0,2000)*1_000_000L;
        float nextTarget=hidden?0:1;
        if(!initialized){
            initialized=true;from=target=alpha=nextTarget;started=now;duration=nextDuration;
        }else{
            alpha=value(now);
            if(nextDuration==0){from=target=alpha=nextTarget;started=now;duration=0;}
            else if(nextTarget!=target||nextDuration!=duration){
                from=alpha;target=nextTarget;started=now;duration=nextDuration;
            }
        }
        frame=frameId;lastTime=now;
        return alpha;
    }

    public float alpha(){return alpha;}
    public void reset(){initialized=false;from=target=alpha=1;duration=0;}

    private float value(long now){
        if(duration==0)return target;
        double amount=Math.clamp(((double)now-(double)started)/duration,0,1);
        return (float)(from+(target-from)*amount);
    }
}
