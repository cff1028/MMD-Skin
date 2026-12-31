package com.shiroha.mmdskin.ui.spatial.backend;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.ui.spatial.lumen.model.MenuBackend.ImageData;
import com.shiroha.mmdskin.ui.spatial.lumen.model.MenuBackend;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.apache.logging.log4j.LogManager;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import java.util.*;

import static org.lwjgl.opengl.GL33C.*;

/** Native inventory icons, requested by visible cells and captured before the NanoVG frame. */
public final class MenuItemIcons implements AutoCloseable {
    private static final int SIZE=64, LIMIT=MenuBackend.ITEM_ICON_CACHE_LIMIT;
    private final Minecraft mc=Minecraft.getInstance();
    private final Map<String,ImageData> cache=new LinkedHashMap<>(LIMIT,.75f,true);
    private final Set<String> pending=new LinkedHashSet<>();
    private Object resourceGeneration;
    private long revision;
    private final MenuRenderTarget target = new MenuRenderTarget(SIZE, SIZE, GL_NEAREST);

    /** Render-thread-only scope read by the output-state mixin on both loaders. */
    public static boolean isCapturing(){return MenuRenderTarget.isCapturing();}

    ImageData image(String id){
        if(id==null||id.isBlank())return null;
        if(cache.containsKey(id))return cache.get(id); // Includes failed/absent items until refresh.
        if(pending.size()<LIMIT)pending.add(id);
        return null;
    }
    void tick(){
        Object generation=mc.getModelManager().getMissingModel();
        if(resourceGeneration!=generation){resourceGeneration=generation;refresh();}
        // No registry-wide bake. At most two visible icons per frame, including first open.
        for(int count=0;count<2&&!pending.isEmpty();count++){
            String id=pending.iterator().next();pending.remove(id);
            ImageData result=null;
            try{
                var key=ResourceLocation.tryParse(id);
                if(key!=null&&BuiltInRegistries.ITEM.containsKey(key)){
                    var stack=new ItemStack(BuiltInRegistries.ITEM.getValue(key));
                    if(!stack.isEmpty())result=capture(id,stack);
                }
            }catch(RuntimeException failure){LogManager.getLogger().warn("Unable to render menu item icon {}",id,failure);}
            cache.put(id,result);
            while(cache.size()>LIMIT)cache.remove(cache.keySet().iterator().next());
        }
    }
    void refresh(){cache.clear();pending.clear();revision++;}

    private ImageData capture(String id,ItemStack item){
        return target.render(buffers -> {
            RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0,16,16,0,1000,21000),ProjectionType.ORTHOGRAPHIC);
            RenderSystem.getModelViewStack().identity().translate(0,0,-11000);
            var gui=new GuiGraphics(mc,buffers);
            gui.renderItem(item,0,0);gui.flush();
            // OutputStateShard routing is suppressed throughout this scope, including
            // clearRenderState: ITEM_ENTITY_TARGET must never draw into the VR GUI/eye.
            target.verifyBound();
            var pixels=MemoryUtil.memAlloc(SIZE*SIZE*4);
            try{
                glBindFramebuffer(GL_READ_FRAMEBUFFER,glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING));
                glBindBuffer(GL_PIXEL_PACK_BUFFER,0);
                glPixelStorei(GL_PACK_ALIGNMENT,1);glPixelStorei(GL_PACK_ROW_LENGTH,0);
                glPixelStorei(GL_PACK_SKIP_PIXELS,0);glPixelStorei(GL_PACK_SKIP_ROWS,0);
                glReadPixels(0,0,SIZE,SIZE,GL_RGBA,GL_UNSIGNED_BYTE,pixels);
                byte[] rgba=new byte[SIZE*SIZE*4];
                for(int y=0;y<SIZE;y++)for(int x=0;x<SIZE;x++){
                    int from=((SIZE-1-y)*SIZE+x)*4,to=(y*SIZE+x)*4,alpha=pixels.get(from+3)&255;
                    // The target contains premultiplied RGB; Canvas accepts straight RGBA.
                    for(int c=0;c<3;c++)rgba[to+c]=(byte)(alpha==0?0:Math.min(255,(pixels.get(from+c)&255)*255/alpha));
                    rgba[to+3]=(byte)alpha;
                }
                return new ImageData("item-icon:"+revision+":"+id,SIZE,SIZE,rgba);
            }finally{MemoryUtil.memFree(pixels);}
        });
    }

    @Override public void close() {
        refresh();
        resourceGeneration = null;
        target.close();
    }
}
