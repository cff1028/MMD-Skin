package com.shiroha.mmdskin.ui.spatial.lumen.render;

import org.lwjgl.system.MemoryStack;
import org.w3c.dom.Element;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import static org.lwjgl.nanovg.NanoVG.*;

public final class TPoseArt {
    private static final Pattern TOKEN = Pattern.compile("[-+]?(?:[0-9]*\\.[0-9]+|[0-9]+\\.?[0-9]*)(?:[eE][-+]?[0-9]+)?|[A-Za-z]");
    private static final Artwork ART = load();
    record Segment(float[] points) {}
    record Contour(float x, float y, List<Segment> segments, boolean hole) {}
    record Artwork(float width, float height, float dx, float dy, List<Contour> contours) {}
    private TPoseArt() {}

    public static void draw(Canvas canvas, float x, float y, float width, float height, int color) {
        float scale = Math.min(width / ART.width, height / ART.height);
        long vg = canvas.vg;
        nvgSave(vg);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            nvgTranslate(vg, x + (width - ART.width * scale) / 2, y + (height - ART.height * scale) / 2);
            nvgScale(vg, scale, scale); nvgTranslate(vg, ART.dx, ART.dy);
            nvgBeginPath(vg);
            for (Contour contour : ART.contours) {
                nvgMoveTo(vg, contour.x, contour.y);
                for (Segment segment : contour.segments) {
                    float[] p = segment.points;
                    if (p.length == 2) nvgLineTo(vg, p[0], p[1]);
                    else nvgBezierTo(vg, p[0], p[1], p[2], p[3], p[4], p[5]);
                }
                nvgClosePath(vg);
                nvgPathWinding(vg, contour.hole ? NVG_HOLE : NVG_SOLID);
            }
            nvgFillColor(vg, Canvas.color(stack, color)); nvgFill(vg);
        } finally { nvgRestore(vg); }
    }

    private static Artwork load() {
        try (InputStream input = TPoseArt.class.getResourceAsStream("/assets/mmdskin/lumen/art/vr-tpose.svg")) {
            if (input == null) throw new IllegalStateException("Missing T-pose SVG");
            return parse(input);
        } catch (Exception error) { throw new IllegalStateException("Cannot read bundled T-pose paths", error); }
    }

    // Deliberately restricted to this authored asset: no external references, scripts, or raster images.
    static Artwork parse(InputStream input) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var root = factory.newDocumentBuilder().parse(input).getDocumentElement();
        String[] box = root.getAttribute("viewBox").split("[,\\s]+");
        float width = Float.parseFloat(box[2]), height = Float.parseFloat(box[3]);
        String transform = ((Element) root.getElementsByTagName("g").item(0)).getAttribute("transform");
        var shift = Pattern.compile("translate\\(([-+0-9.]+)[,\\s]+([-+0-9.]+)\\)").matcher(transform);
        if (!shift.matches()) throw new IllegalArgumentException("Expected authored SVG translation");
        List<Contour> result = new ArrayList<>();
        var paths = root.getElementsByTagName("path");
        for (int i = 0; i < paths.getLength(); i++) {
            List<Contour> contours = path(((Element) paths.item(i)).getAttribute("d"));
            // SVG uses non-zero winding. NanoVG requires holes to be marked explicitly.
            double outer = contours.stream().mapToDouble(TPoseArt::area).boxed()
                    .max(java.util.Comparator.comparingDouble(Math::abs)).orElse(0.0);
            for (Contour contour : contours) result.add(new Contour(contour.x, contour.y, contour.segments,
                    area(contour) * outer < 0));
        }
        return new Artwork(width, height, Float.parseFloat(shift.group(1)), Float.parseFloat(shift.group(2)), List.copyOf(result));
    }

    private static List<Contour> path(String data) {
        var matcher = TOKEN.matcher(data);
        List<String> tokens = new ArrayList<>(); while (matcher.find()) tokens.add(matcher.group());
        List<Contour> contours = new ArrayList<>(); List<Segment> segments = null;
        float x = 0, y = 0, sx = 0, sy = 0; char command = ' ';
        for (int i = 0; i < tokens.size();) {
            String token = tokens.get(i);
            if (Character.isLetter(token.charAt(0))) { command = token.charAt(0); i++; }
            if (command == 'z' || command == 'Z') { x = sx; y = sy; command = ' '; continue; }
            char upper = Character.toUpperCase(command);
            int size = switch (upper) { case 'M', 'L' -> 2; case 'C' -> 6; default -> throw new IllegalArgumentException("Unsupported SVG command " + command); };
            float[] points = new float[size];
            for (int j = 0; j < size; j++) points[j] = Float.parseFloat(tokens.get(i++)) + (Character.isLowerCase(command) ? (j % 2 == 0 ? x : y) : 0);
            x = points[size - 2]; y = points[size - 1];
            if (upper == 'M') {
                if (segments != null) contours.add(new Contour(sx, sy, List.copyOf(segments), false));
                sx = x; sy = y; segments = new ArrayList<>(); command = command == 'm' ? 'l' : 'L';
            } else {
                if (segments == null) throw new IllegalArgumentException("Path must start with move");
                segments.add(new Segment(points));
            }
        }
        if (segments != null) contours.add(new Contour(sx, sy, List.copyOf(segments), false));
        return contours;
    }

    private static double area(Contour contour) {
        double area = 0; float x = contour.x, y = contour.y;
        for (Segment segment : contour.segments) {
            float[] p = segment.points;
            float startX = x, startY = y;
            for (int sample = 1; sample <= (p.length == 2 ? 1 : 16); sample++) {
                float t = sample / 16f, u = 1 - t;
                float nx = p.length == 2 ? p[0] : u*u*u*startX + 3*u*u*t*p[0] + 3*u*t*t*p[2] + t*t*t*p[4];
                float ny = p.length == 2 ? p[1] : u*u*u*startY + 3*u*u*t*p[1] + 3*u*t*t*p[3] + t*t*t*p[5];
                area += x * (double) ny - nx * (double) y; x = nx; y = ny;
            }
        }
        return area + x * (double) contour.y - contour.x * (double) y;
    }
}
