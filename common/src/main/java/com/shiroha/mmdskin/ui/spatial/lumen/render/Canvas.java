package com.shiroha.mmdskin.ui.spatial.lumen.render;

import org.lwjgl.nanovg.NVGColor;
import org.lwjgl.nanovg.NVGPaint;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import com.shiroha.mmdskin.ui.spatial.lumen.model.MenuBackend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;

import static org.lwjgl.nanovg.NanoVG.*;
import static org.lwjgl.nanovg.NanoVGGL3.NVG_IMAGE_NODELETE;
import static org.lwjgl.nanovg.NanoVGGL3.nvglCreateImageFromHandle;

/** Draw in a fixed 1440 by 900 logical coordinate system. */
public final class Canvas {
    public static final int WIDTH = 1440;
    public static final int HEIGHT = 900;
    private static final float SCROLL_FADE_HEIGHT = 24;
    public final long vg;
    public final PageImages pageImages = new PageImages(this);
    public final PageImages sidebarImage = new PageImages(this);
    public final PageImages dialogImage = new PageImages(this);
    private final int regularFont;
    private final int boldFont;
    private final LinkedHashMap<String, CachedImage> images = new LinkedHashMap<>(16, .75f, true);
    private long imageBytes;
    private MenuBackend.PreviewTexture previewTexture;
    private int previewImage;
    private boolean previewUsed;
    private record CachedImage(int handle, int bytes) {}

    public Canvas(long vg) {
        this.vg = vg;
        regularFont = loadFont("ui", false);
        int bold = loadFont("ui-bold", true);
        boldFont = bold < 0 ? regularFont : bold;
        if (regularFont < 0) {
            throw new IllegalStateException("No usable font. Set -Dlumen.font=/path/to/a/CJK-font.ttf");
        }
    }

    private int loadFont(String name, boolean bold) {
        List<String> candidates = new ArrayList<>();
        String custom = System.getProperty(bold ? "lumen.font.bold" : "lumen.font");
        if (custom != null && !custom.isBlank()) candidates.add(custom);
        // Android system fonts are ordinary files; prefer CJK so the Chinese menu stays readable.
        if (bold) {
            candidates.add("/system/fonts/NotoSansCJK-Bold.ttc");
            candidates.add("/system/fonts/NotoSansSC-Bold.otf");
        }
        candidates.add("/system/fonts/NotoSansCJK-Regular.ttc");
        candidates.add("/system/fonts/NotoSansCJK-VF.ttc");
        candidates.add("/system/fonts/NotoSansSC-VF.otf");
        candidates.add(bold ? "/system/fonts/Roboto-Bold.ttf" : "/system/fonts/Roboto-Regular.ttf");
        candidates.add(bold ? "/system/fonts/RobotoStatic-Bold.ttf" : "/system/fonts/RobotoStatic-Regular.ttf");
        String windir = System.getenv().getOrDefault("WINDIR", "C:/Windows");
        candidates.add(windir + (bold ? "/Fonts/msyhbd.ttc" : "/Fonts/msyh.ttc"));
        candidates.add(windir + (bold ? "/Fonts/segoeuib.ttf" : "/Fonts/segoeui.ttf"));
        candidates.add("/System/Library/Fonts/PingFang.ttc");
        if (bold) candidates.add("/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc");
        candidates.add("/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc");
        if (bold) candidates.add("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf");
        candidates.add("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf");
        for (String candidate : candidates) {
            if (Files.isRegularFile(Path.of(candidate))) {
                int font = nvgCreateFontAtIndex(vg, name, candidate, 0);
                if (font >= 0) return font;
            }
        }
        return -1;
    }

    public void fill(float x, float y, float w, float h, float r, int argb) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            nvgBeginPath(vg);
            nvgRoundedRect(vg, x, y, w, h, r);
            nvgFillColor(vg, color(stack, argb));
            nvgFill(vg);
        }
    }

    public void stroke(float x, float y, float w, float h, float r, int argb, float width) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            nvgBeginPath(vg);
            nvgRoundedRect(vg, x, y, w, h, r);
            nvgStrokeColor(vg, color(stack, argb));
            nvgStrokeWidth(vg, width);
            nvgStroke(vg);
        }
    }

    public void text(String text, float x, float y, float size, int argb) {
        drawText(text, x, y, size, argb, regularFont, NVG_ALIGN_LEFT | NVG_ALIGN_TOP);
    }

    public void textBold(String text, float x, float y, float size, int argb) {
        drawText(text, x, y, size, argb, boldFont, NVG_ALIGN_LEFT | NVG_ALIGN_TOP);
    }

    /** Restrained label weight; avoids artificially thickening CJK glyphs. */
    public void textMedium(String text, float x, float y, float size, int argb) {
        text(text, x, y, size, argb);
    }

    public void textCenter(String text, float x, float y, float size, int argb) {
        drawText(text, x, y, size, argb, regularFont, NVG_ALIGN_CENTER | NVG_ALIGN_TOP);
    }

    public void textAtCenter(String text, float centerX, float centerY, float size, int argb) {
        // The font's line box reserves more room below typical label glyphs for descenders.
        float opticalCenterY = centerY + size * .05f;
        drawText(text, centerX, opticalCenterY, size, argb, regularFont, NVG_ALIGN_CENTER | NVG_ALIGN_MIDDLE);
    }

    public void textOnBaseline(String text, float x, float baseline, float size, int argb, boolean bold) {
        drawText(text, x, baseline, size, argb, bold ? boldFont : regularFont, NVG_ALIGN_LEFT | NVG_ALIGN_BASELINE);
    }

    private void drawText(String text, float x, float y, float size, int argb, int font, int align) {
        if (text == null || text.isEmpty()) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            nvgFontFaceId(vg, font);
            nvgFontSize(vg, size);
            nvgTextAlign(vg, align);
            nvgFillColor(vg, color(stack, argb));
            nvgText(vg, x, y, text);
        }
    }

    public float width(String text, float size) {
        return width(text, size, false);
    }

    public float width(String text, float size, boolean bold) {
        nvgFontFaceId(vg, bold ? boldFont : regularFont);
        nvgFontSize(vg, size);
        nvgTextAlign(vg, NVG_ALIGN_LEFT | NVG_ALIGN_TOP);
        return nvgTextBounds(vg, 0, 0, text, (float[]) null);
    }

    public void line(float x1, float y1, float x2, float y2, int argb, float width) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            nvgBeginPath(vg);
            nvgMoveTo(vg, x1, y1);
            nvgLineTo(vg, x2, y2);
            nvgStrokeWidth(vg, width);
            nvgStrokeColor(vg, color(stack, argb));
            nvgLineCap(vg, NVG_ROUND);
            nvgStroke(vg);
        }
    }

    public void circle(float x, float y, float radius, int argb) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            nvgBeginPath(vg);
            nvgCircle(vg, x, y, radius);
            nvgFillColor(vg, color(stack, argb));
            nvgFill(vg);
        }
    }

    public void gradient(float x, float y, float w, float h, float r, int top, int bottom) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            NVGPaint paint = NVGPaint.malloc(stack);
            nvgLinearGradient(vg, x, y, x, y + h, color(stack, top), color(stack, bottom), paint);
            nvgBeginPath(vg);
            nvgRoundedRect(vg, x, y, w, h, r);
            nvgFillPaint(vg, paint);
            nvgFill(vg);
        }
    }

    /** Mask only the edges with content beyond the viewport, on a transparent foreground layer. */
    public void fadeScrollEdges(float x, float top, float width, float bottom, float hiddenAbove, float hiddenBelow) {
        if (bottom <= top || (hiddenAbove <= 0 && hiddenBelow <= 0)) return;
        float limit = Math.min(SCROLL_FADE_HEIGHT, (bottom - top) / 2);
        float upper = Math.min(limit, hiddenAbove), lower = Math.min(limit, hiddenBelow);
        save();
        nvgGlobalCompositeOperation(vg, NVG_DESTINATION_OUT);
        if (upper > 0) gradient(x, top, width, upper, 0, 0xFFFFFFFF, 0x00FFFFFF);
        if (lower > 0) gradient(x, bottom - lower, width, lower, 0, 0x00FFFFFF, 0xFFFFFFFF);
        restore();
    }

    /** Draw a real cached resource with cover cropping; skin faces retain their pixel-art sampling. */
    public boolean image(MenuBackend.ImageData source, float x, float y, float width, float height, float radius, boolean pixelated) {
        if (source == null || source.width() <= 0 || source.height() <= 0 || source.width() > 1024 || source.height() > 1024
                || source.rgba() == null || source.rgba().length != source.width() * source.height() * 4 || width <= 0 || height <= 0) return false;
        String key = source.key() + (pixelated ? "#nearest" : "#linear");
        CachedImage cached = images.get(key);
        if (cached == null) {
            var pixels = MemoryUtil.memAlloc(source.rgba().length);
            try {
                pixels.put(source.rgba()).flip();
                int handle = nvgCreateImageRGBA(vg, source.width(), source.height(), pixelated ? NVG_IMAGE_NEAREST : 0, pixels);
                if (handle == 0) return false;
                cached = new CachedImage(handle, source.rgba().length); images.put(key, cached); imageBytes += cached.bytes();
            } finally { MemoryUtil.memFree(pixels); }
        }
        float scale = Math.max(width / source.width(), height / source.height());
        float imageWidth = source.width() * scale, imageHeight = source.height() * scale;
        paintImage(cached.handle(), x, y, width, height, radius, imageWidth, imageHeight);
        return true;
    }

    /**
     * Borrow the render target directly. NanoVG must neither upload its pixels nor delete the GL
     * texture.
     */
    public boolean preview(MenuBackend.PreviewTexture source, float x, float y, float width, float height) {
        if (source == null) return false;
        if (previewTexture != source) {
            clearPreview();
            previewImage = nvglCreateImageFromHandle(vg, source.id(), source.width(), source.height(),
                    NVG_IMAGE_NODELETE | NVG_IMAGE_FLIPY | NVG_IMAGE_PREMULTIPLIED);
            if (previewImage == 0) return false;
            previewTexture = source;
        }
        previewUsed = true;
        paintImage(previewImage, x, y, width, height, 0, width, height);
        return true;
    }

    private void clearPreview() {
        if (previewImage != 0) nvgDeleteImage(vg, previewImage);
        previewImage = 0;
        previewTexture = null;
    }

    void paintImage(int handle, float x, float y, float width, float height, float radius,
                            float imageWidth, float imageHeight) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            NVGPaint paint = NVGPaint.malloc(stack);
            nvgImagePattern(vg, x + (width - imageWidth) / 2, y + (height - imageHeight) / 2,
                    imageWidth, imageHeight, 0, handle, 1, paint);
            nvgBeginPath(vg); nvgRoundedRect(vg, x, y, width, height, radius); nvgFillPaint(vg, paint); nvgFill(vg);
        }
    }

    public void clearLayers() {
        pageImages.close();
        sidebarImage.close();
        dialogImage.close();
    }

    /** Call after NanoVG submits the frame: never free a texture still referenced by its draw batch. */
    public void finishFrame() {
        pageImages.finishFrame();
        sidebarImage.finishFrame();
        dialogImage.finishFrame();
        if (!previewUsed && previewTexture != null) clearPreview();
        previewUsed = false;
        int itemIcons=(int)images.keySet().stream().filter(k->k.startsWith("item-icon:")).count();
        var oldest = images.entrySet().iterator();
        while (oldest.hasNext()) {
            var entry=oldest.next();boolean item=entry.getKey().startsWith("item-icon:");
            if(images.size()>128||imageBytes>16*1024*1024||item&&itemIcons>MenuBackend.ITEM_ICON_CACHE_LIMIT){
                nvgDeleteImage(vg,entry.getValue().handle());imageBytes-=entry.getValue().bytes();oldest.remove();
                if(item)itemIcons--;
            }
        }
    }

    /** Outside a NanoVG frame only; item images belong to the current menu session. */
    public void clearItemIcons() {
        clearPreview();
        var iterator=images.entrySet().iterator();
        while(iterator.hasNext()){
            var entry=iterator.next();
            if(entry.getKey().startsWith("item-icon:")){
                nvgDeleteImage(vg,entry.getValue().handle());imageBytes-=entry.getValue().bytes();iterator.remove();
            }
        }
    }

    /** Soft outer shadow. Its hollow centre does not darken a translucent panel's interior. */
    public void shadow(float x, float y, float w, float h, float r, float blur, float offsetY, int argb) {
        if (blur <= 0 || (argb >>> 24) == 0) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            NVGPaint paint = NVGPaint.malloc(stack);
            nvgBoxGradient(vg, x, y+offsetY, w, h, r, blur, color(stack,argb), color(stack,argb & 0x00ffffff), paint);
            nvgBeginPath(vg);
            nvgRect(vg,x-blur*2,y+offsetY-blur*2,w+blur*4,h+blur*4);
            nvgRoundedRect(vg,x,y,w,h,r);
            nvgPathWinding(vg,NVG_HOLE);
            nvgFillPaint(vg,paint);
            nvgFill(vg);
        }
    }

    public static NVGColor color(MemoryStack stack, int argb) {
        return NVGColor.malloc(stack).r(((argb >>> 16) & 255) / 255f)
            .g(((argb >>> 8) & 255) / 255f).b((argb & 255) / 255f).a(((argb >>> 24) & 255) / 255f);
    }

    public void save() { nvgSave(vg); }
    public void restore() { nvgRestore(vg); }
    public void clip(float x, float y, float w, float h) { nvgIntersectScissor(vg, x, y, w, h); }
    public void alpha(float alpha) { nvgGlobalAlpha(vg, alpha); }
    public void translate(float x, float y) { nvgTranslate(vg, x, y); }
    public void scale(float amount) { nvgScale(vg, amount, amount); }
}
