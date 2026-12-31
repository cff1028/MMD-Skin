package com.shiroha.mmdskin.ui.spatial;

import com.shiroha.mmdskin.ui.spatial.lumen.ui.SurfaceSpec;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DesktopMenuViewportTest {
    @Test void desktopFitUsesSeventyPercentForWristAndEightyForDetail() {
        for (var surface : new SurfaceSpec[]{SurfaceSpec.detail(), SurfaceSpec.wrist()}) {
            for (int[] size : new int[][]{{1440,900},{3440,1440},{480,960}}) {
                float previous = Math.min(size[0]*.94f/surface.width(),size[1]*.92f/surface.height());
                var rest = DesktopMenuViewport.fit(size[0],size[1],surface);
                float fraction = surface.equals(SurfaceSpec.wrist()) ? .7f : .8f;
                assertEquals(surface.width()*previous*fraction,rest.width(),.001f);
                assertEquals(surface.height()*previous*fraction,rest.height(),.001f);
                for (float scale : new float[]{.88f,1,1.016f}) {
                    var view=DesktopMenuViewport.fit(size[0],size[1],surface,scale);
                    assertEquals(size[0]/2f,view.left()+view.width()/2,.001f);
                    assertEquals(size[1]/2f,view.top()+view.height()/2,.001f);
                    Vector3f p=view.projection().transformPosition(new Vector3f(.25f,-.25f,0));
                    assertEquals(surface.x()+.75f*surface.width(),view.logicalX((p.x+1)*size[0]/2),.001f);
                    assertEquals(surface.y()+.75f*surface.height(),view.logicalY((1-p.y)*size[1]/2),.001f);
                }
            }
        }
    }

    @Test void changingBothAxesSharesOneGeometryWithPickingAndTheOpeningAnimation() {
        for (int[] size : new int[][]{{1440,900},{3440,1440},{480,960},{1,1}}) {
            var wrist = DesktopMenuViewport.fit(size[0], size[1], SurfaceSpec.wrist());
            var detail = DesktopMenuViewport.fit(size[0], size[1], SurfaceSpec.detail());
            for (var live : new SurfaceSpec[]{SurfaceSpec.detail(), SurfaceSpec.wrist()}) {
                for (float mix : new float[]{-.03f, 0, .42f, 1, 1.03f}) {
                    float opening = .94f;
                    var view = DesktopMenuViewport.transitioning(size[0], size[1], live, mix, opening);
                    assertEquals((wrist.width() + mix * (detail.width() - wrist.width())) * opening, view.width(), .001);
                    assertEquals((wrist.height() + mix * (detail.height() - wrist.height())) * opening, view.height(), .001);
                    var point = view.projection().transformPosition(new Vector3f(.35f, -.19f, 0));
                    assertEquals(live.x() + .85f * live.width(), view.logicalX((1 + point.x) * size[0] / 2), .001);
                    assertEquals(live.y() + .69f * live.height(), view.logicalY((1 - point.y) * size[1] / 2), .001);
                }
            }
        }
    }

    @Test void pointerAndProjectionAgreeAtEveryCornerAcrossGuiScales() {
        for (int[] size : new int[][]{{1920,1080},{960,540},{480,270},{320,240},{1080,1920}}) {
            for (SurfaceSpec surface : new SurfaceSpec[]{SurfaceSpec.detail(),SurfaceSpec.wrist()}) {
                var view=DesktopMenuViewport.fit(size[0],size[1],surface);
                assertTrue(view.left()>=0 && view.top()>=0);
                assertEquals(surface.width()/surface.height(),view.width()/view.height(),1e-5);
                for(int x=0;x<=1;x++)for(int y=0;y<=1;y++){
                    float screenX=view.left()+x*view.width(),screenY=view.top()+y*view.height();
                    assertEquals(surface.x()+x*surface.width(),view.logicalX(screenX),.001);
                    assertEquals(surface.y()+y*surface.height(),view.logicalY(screenY),.001);
                    Vector3f ndc=view.projection().transformPosition(new Vector3f(x-.5f,.5f-y,0));
                    assertEquals(screenX,(ndc.x+1)*size[0]/2,.001);
                    assertEquals(screenY,(1-ndc.y)*size[1]/2,.001);
                }
            }
        }
    }
    @Test void outsidePointerStaysOutsideAndMinimizedWindowRemainsFinite() {
        var view=DesktopMenuViewport.fit(0,0,SurfaceSpec.detail());
        assertTrue(view.projection().isFinite());
        assertTrue(view.logicalX(view.left()-1)<view.surface().x());
        assertTrue(view.logicalY(view.top()-1)<view.surface().y());
    }
}
