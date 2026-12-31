package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.asset.catalog.ModelInfo;
import com.shiroha.mmdskin.config.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.util.*;

public final class HeldItemSettingsScreen extends Screen {
    private final Screen parent;
    private final HeldItemEditor editor;
    private int page,x,y,w,h;
    private boolean committed;
    private String sourceModel="当前模型",sourceRule="默认物品配置",message="物品 → 标签 → 默认；修改即时预览，保存后写入模型目录。";
    public HeldItemSettingsScreen(String model,Screen parent){
        super(Component.literal("手持物品配置 · "+model));this.parent=parent;
        ModelConfigManager.getConfig(model);editor=new HeldItemEditor(ModelConfigManager.profiles(),model);
    }
    private Button button(String text,int bx,int by,int bw,Runnable action){return addRenderableWidget(Button.builder(Component.literal(text),b->run(action)).bounds(bx,by,bw,20).build());}
    private int row(int index){return y+57+index*Math.min(27,Math.max(20,(h-125)/5));}
    private void run(Runnable action){try{action.run();}catch(RuntimeException failure){message=failure.getMessage();}}
    private void changed(){rebuildWidgets();}
    @Override protected void init(){
        w=Math.min(width-12,640);h=Math.min(height-12,350);x=(width-w)/2;y=(height-h)/2;
        int col=(w-24)/3;String[] tabs={"参数编辑","选择配置对象","复制与管理"};
        for(int i=0;i<3;i++){final int next=i;button(tabs[i],x+8+i*(col+4),y+24,col,()->{page=next;changed();});}
        if(page==0)edit();else if(page==1)select();else manage();
        button("保存并返回",x+8,y+h-26,(w-20)/2,()->{editor.flush();committed=true;onClose();});
        button("取消未保存的调整",x+12+(w-20)/2,y+h-26,(w-20)/2,this::onClose);
    }
    private String scope(){return switch(editor.scope()){case DEFAULT->"默认物品配置";case ITEM->"物品："+editor.target();case TAG->"标签：#"+editor.target();};}
    private void edit(){
        button(scope(),x+8,y+55,w-16,()->{page=1;changed();});
        String[] labels={"缩放","偏移 X","偏移 Y","偏移 Z","旋转 X","旋转 Y","旋转 Z"};
        int gap=Math.max(21,Math.min(32,(h-130)/4)),cw=(w-20)/2;
        for(int i=0;i<7;i++)addRenderableWidget(new TransformSlider(x+8+(i%2)*(cw+4),y+82+(i/2)*gap,cw,20,i,labels[i]));
        int yy=y+82+3*gap;
        button(editor.scope()==HeldItemEditor.Scope.DEFAULT?"重置默认参数":"删除这条规则，恢复继承",x+12+cw,yy,cw,()->{editor.deleteRule();message="已删除 / 重置规则";changed();});
    }
    private void select(){
        int col=(w-24)/3;String[] scopes={"默认","单个物品","物品标签"};
        for(int i=0;i<3;i++){final int index=i;button(scopes[i],x+8+i*(col+4),row(0),col,()->{editor.scope(HeldItemEditor.Scope.values()[index]);changed();});}
        var input=addRenderableWidget(new EditBox(font,x+8,row(1),w-98,20,Component.literal("物品或标签 ID")));input.setEditable(editor.scope()!=HeldItemEditor.Scope.DEFAULT);input.setMaxLength(256);input.setValue(editor.target());
        button("载入 ID",x+w-86,row(1),78,()->{editor.target(input.getValue());message="已载入 "+scope();changed();}).active=editor.scope()!=HeldItemEditor.Scope.DEFAULT;
        button("当前主手物品",x+8,row(2),col,()->held(false,false));button("当前副手物品",x+12+col,row(2),col,()->held(true,false));button("主手标签（切换）",x+16+2*col,row(2),col,()->held(false,true));
        var rules=editor.rules();String current=editor.scope()==HeldItemEditor.Scope.DEFAULT?rules.getFirst():(editor.scope()==HeldItemEditor.Scope.TAG?"#":"")+editor.target();
        button("已有配置："+current,x+8,row(3),w-16,()->{editor.selectRule(rules.get((rules.indexOf(current)+1)%rules.size()));changed();});
        button("标签优先级："+editor.priority()+"  −",x+8,row(4),(w-20)/2,()->{editor.priority(editor.priority()-1);changed();}).active=editor.scope()==HeldItemEditor.Scope.TAG;
        button("标签优先级："+editor.priority()+"  +",x+12+(w-20)/2,row(4),(w-20)/2,()->{editor.priority(editor.priority()+1);changed();}).active=editor.scope()==HeldItemEditor.Scope.TAG;
        button("创建 / 保存当前规则",x+8,row(5),w-16,()->{editor.saveRule();message="规则已保存";changed();});
    }
    private void held(boolean off,boolean tag){var player=Minecraft.getInstance().player;if(player==null)throw new IllegalArgumentException("请先进入世界");var stack=off?player.getOffhandItem():player.getMainHandItem();if(stack.isEmpty())throw new IllegalArgumentException("该手没有物品");editor.held(HeldItemRuntime.id(stack),HeldItemRuntime.tags(stack),tag);changed();}
    private void manage(){
        var models=new ArrayList<String>(List.of("当前模型","全局默认"));ModelInfo.scanModels().stream().map(ModelInfo::getFolderName).filter(n->!models.contains(n)).forEach(models::add);
        button("便捷复制 · 来源："+sourceModel,x+8,row(0),w-16,()->{sourceModel=models.get((models.indexOf(sourceModel)+1)%models.size());sourceRule="默认物品配置";if(!sourceModel.equals("当前模型")&&!sourceModel.equals("全局默认"))ModelConfigManager.getConfig(sourceModel);changed();});
        var rules=editor.sourceRules(sourceModel.equals("当前模型")?editor.model():sourceModel);
        button("来源规则："+sourceRule,x+8,row(1),w-16,()->{sourceRule=rules.get((rules.indexOf(sourceRule)+1)%rules.size());changed();});
        button("将来源参数载入当前编辑规则",x+8,row(2),w-16,()->{editor.copyFrom(sourceModel.equals("当前模型")?editor.model():sourceModel,sourceRule);page=0;message="已复制到当前规则，可继续修改";changed();});
        button("将本模型整套配置设为全局默认",x+8,row(3),w-16,()->{editor.useAsGlobalDefault();message="已复制到全局默认";});
        button("删除本模型整套配置，恢复继承全局",x+8,row(4),w-16,()->{editor.deleteModelProfile();message="本模型正在继承全局默认";changed();});
        button("删除全局物品默认配置",x+8,row(5),w-16,()->{editor.deleteGlobalDefault();message="已删除全局默认";changed();});
    }
    @Override public void onClose(){if(!committed)editor.cancel();Minecraft.getInstance().setScreen(parent);}
    @Override public void removed(){if(!committed)editor.cancel();super.removed();}
    @Override public boolean isPauseScreen(){return false;}
    @Override public void renderBackground(GuiGraphics g,int mx,int my,float dt){}
    @Override public void render(GuiGraphics g,int mx,int my,float dt){g.fill(x,y,x+w,y+h,0xEC101A24);g.drawCenteredString(font,title,width/2,y+8,0xFFB4DAFF);g.drawCenteredString(font,font.plainSubstrByWidth(message,w-16),width/2,y+h-40,0xFFDDDDDD);super.render(g,mx,my,dt);}
    private final class TransformSlider extends AbstractSliderButton {
        final int index;final String label;final double min,max;
        TransformSlider(int x,int y,int w,int h,int index,String label){super(x,y,w,h,Component.empty(),0);this.index=index;this.label=label;min=index==0?.25:index<4?-1:-180;max=index==0?2:index<4?1:180;value=(editor.value().value(index)-min)/(max-min);updateMessage();}
        protected void updateMessage(){setMessage(Component.literal(label+": "+String.format(Locale.ROOT,index<4?"%.2f":"%.0f°",editor.value().value(index))));}
        protected void applyValue(){editor.value(index,(float)(min+value*(max-min)));updateMessage();}
    }
}
