package com.shiroha.mmdskin.renderer.integration.player;

import com.shiroha.mmdskin.config.HeldItemUiHideMode;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HeldItemFadeTest {
    private static final long MS=1_000_000L;

    @Test void defaultTransitionUsesWallClockAtDifferentFrameRates(){
        for(int hz:new int[]{30,60,72,90,120,144}){
            HeldItemFade fade=new HeldItemFade();
            assertEquals(1,fade.sample(0,0,false,100));
            assertEquals(1,fade.sample(1,MS,true,100));
            for(int i=1;i<=hz;i++){
                long elapsed=Math.round(i*1_000_000_000.0/hz);
                float expected=(float)Math.max(0,1-elapsed/(100.0*MS));
                assertEquals(expected,fade.sample(i+1,MS+elapsed,true,100),.000001f,"Hz="+hz);
            }
            assertEquals(0,fade.sample(hz+2,2000*MS,false,100));
            assertEquals(.5f,fade.sample(hz+3,2050*MS,false,100),.000001f);
            assertEquals(1,fade.sample(hz+4,2100*MS,false,100));
        }
    }

    @Test void bothHandsEyesAndMirrorsReuseOneSampleEvenIfSettingsChangeMidFrame(){
        HeldItemFade fade=new HeldItemFade();fade.sample(0,0,false,100);fade.sample(1,MS,true,100);
        float value=fade.sample(2,26*MS,true,100);
        assertEquals(.75f,value,.000001f);
        for(int pass=0;pass<6;pass++)assertEquals(value,fade.sample(2,(27+pass)*MS,false,0));
        assertEquals(1,fade.sample(3,34*MS,false,0));
    }

    @Test void rapidOpenCloseReversesFromVisibleOpacityWithoutPopping(){
        HeldItemFade fade=new HeldItemFade();fade.sample(0,0,false,100);fade.sample(1,MS,true,100);
        assertEquals(.5f,fade.sample(2,51*MS,false,100));
        assertEquals(.75f,fade.sample(3,101*MS,false,100));
        assertEquals(1,fade.sample(4,151*MS,false,100));
    }

    @Test void hideInterruptsAnUnfinishedFadeInAtItsCurrentOpacity(){
        HeldItemFade fade=new HeldItemFade();
        assertEquals(0,fade.sample(0,0,true,100));
        assertEquals(0,fade.sample(1,MS,false,100));
        assertEquals(.4f,fade.sample(2,41*MS,false,100),.000001f);
        // A new UI event at the same wall-clock instant reverses without finishing the fade-in.
        assertEquals(.4f,fade.sample(3,41*MS,true,100),.000001f);
        assertEquals(.3f,fade.sample(4,66*MS,true,100),.000001f);
        assertEquals(0,fade.sample(5,141*MS,true,100));
    }

    @Test void showInterruptsAnUnfinishedFadeOutBeforeTheItemDisappears(){
        HeldItemFade fade=new HeldItemFade();
        fade.sample(0,0,false,100);
        fade.sample(1,MS,true,100);
        assertEquals(.6f,fade.sample(2,41*MS,true,100),.000001f);
        assertEquals(.6f,fade.sample(3,41*MS,false,100),.000001f);
        assertEquals(.7f,fade.sample(4,66*MS,false,100),.000001f);
        assertEquals(1,fade.sample(5,141*MS,false,100));
    }

    @Test void repeatedReversalsStayContinuousAndImmediatelyFollowTheNewestDirection(){
        HeldItemFade fade=new HeldItemFade();
        long frame=0,time=MS;
        fade.sample(frame++,0,false,100);
        boolean hidden=true;
        float before=fade.sample(frame++,time,hidden,100);
        for(int reversal=0;reversal<16;reversal++){
            time+=20*MS;
            float moving=fade.sample(frame++,time,hidden,100);
            assertTrue(moving>0&&moving<1,"An interrupted transition must not snap to an endpoint");
            assertTrue(hidden?moving<before:moving>before,"The newest target controls the next frame");
            hidden=!hidden;
            float reversed=fade.sample(frame++,time,hidden,100);
            assertEquals(moving,reversed,"Reversing at the same instant must preserve opacity");
            before=reversed;
        }
        assertEquals(hidden?0:1,fade.sample(frame,time+100*MS,hidden,100));
    }

    @Test void extendingAndShorteningDurationMidFadeDoesNotRestartFromAnEndpoint(){
        HeldItemFade fade=new HeldItemFade();
        fade.sample(0,0,true,100);
        fade.sample(1,MS,false,100);
        assertEquals(.4f,fade.sample(2,41*MS,false,200),.000001f);
        assertEquals(.55f,fade.sample(3,91*MS,false,200),.000001f);
        assertEquals(.55f,fade.sample(4,91*MS,false,50),.000001f);
        assertEquals(.775f,fade.sample(5,116*MS,false,50),.000001f);
        assertEquals(1,fade.sample(6,141*MS,false,50));
    }

    @Test void changingPolicyWhileInventoryIsOpenReversesOrContinuesWithoutRestarting(){
        var inventory=HeldItemUiState.of(HeldItemUiState.ScreenKind.GAMEPLAY,false,false,false);
        HeldItemFade fade=new HeldItemFade();
        fade.sample(0,0,inventory.hides(HeldItemUiHideMode.MENU_UI),100);
        fade.sample(1,MS,inventory.hides(HeldItemUiHideMode.ALL_UI),100);
        assertEquals(.6f,fade.sample(2,41*MS,inventory.hides(HeldItemUiHideMode.MENU_UI),100),.000001f);
        assertEquals(.68f,fade.sample(3,61*MS,inventory.hides(HeldItemUiHideMode.NEVER),100),.000001f);
        // MENU_UI -> NEVER has the same target here and must not postpone completion.
        assertEquals(1,fade.sample(4,141*MS,inventory.hides(HeldItemUiHideMode.NEVER),100));
    }

    @Test void zeroDurationCanInterruptEitherDirectionAndLaterResumeNormalFading(){
        HeldItemFade fade=new HeldItemFade();
        fade.sample(0,0,true,100);
        fade.sample(1,MS,false,100);
        assertEquals(.5f,fade.sample(2,51*MS,false,100),.000001f);
        assertEquals(0,fade.sample(3,51*MS,true,0));
        assertEquals(1,fade.sample(4,52*MS,false,0));
        assertEquals(1,fade.sample(5,53*MS,true,100));
        assertEquals(.5f,fade.sample(6,103*MS,true,100),.000001f);
        assertEquals(1,fade.sample(7,103*MS,false,0));
    }

    @Test void pausedTicksAndLongFrameGapsStillFinishTheFade(){
        HeldItemFade fade=new HeldItemFade();fade.sample(0,0,false,100);fade.sample(1,MS,true,100);
        assertEquals(0,fade.sample(2,30_000*MS,true,100));
        assertEquals(0,fade.sample(3,30_001*MS,false,100));
        assertEquals(1,fade.sample(4,30_101*MS,false,100));
    }

    @Test void immediateTransitionsDurationChangesAndBackwardTimeStayBounded(){
        HeldItemFade fade=new HeldItemFade();fade.sample(0,0,false,100);fade.sample(1,MS,true,100);
        assertEquals(.5f,fade.sample(2,51*MS,true,200));
        assertEquals(.5f,fade.sample(3,49*MS,true,200));
        assertEquals(.25f,fade.sample(4,151*MS,true,200));
        assertEquals(1,fade.sample(5,152*MS,false,0));
        assertEquals(0,fade.sample(6,153*MS,true,-1));
    }

    @Test void newWorldStartsAtItsCurrentPolicyWithoutRetainingAnOldFade(){
        HeldItemFade fade=new HeldItemFade();assertEquals(0,fade.sample(0,0,true,100));
        fade.reset();assertEquals(1,fade.sample(0,1,false,100));
        fade.reset();assertEquals(0,fade.sample(0,2,true,100));
    }
}
