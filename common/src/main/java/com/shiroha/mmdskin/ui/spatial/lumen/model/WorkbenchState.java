package com.shiroha.mmdskin.ui.spatial.lumen.model;

import java.util.List;

public record WorkbenchState(String model, boolean equipped, boolean inWorld, Calibration calibration,
                             Items items, Capture capture) {
    public record Knob(String id, String label, double value, double min, double max, double step, String unit) {}
    public record Calibration(List<Knob> knobs, boolean local, boolean global, boolean dirty,
                              double savedScale, double draftScale, String source) {}
    public record Items(String scope, String target, String name, boolean exists, boolean local, boolean global,
                        int changes, String source, String sample, String sampleName, boolean left,
                        List<Knob> knobs, int priority) {}
    public record Capture(boolean active, String status, float progress, boolean ready, boolean trigger,
                          boolean completed, int seconds) {
        public static Capture idle(){return new Capture(false,"",0,false,false,false,0);}
    }
    public record Choice(String id, String name, String detail, String icon, boolean configured) {}
    public record Choices(List<Choice> entries, int total, int page, int pages) {
        public static Choices empty(){return new Choices(List.of(),0,0,1);}
    }
}
