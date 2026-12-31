package com.shiroha.mmdskin.config;

/** Inherit a complete transform so fields from different fallback rules cannot mix. */
public record HeldItemTransform(float scale,float offsetX,float offsetY,float offsetZ,
                                float rotationX,float rotationY,float rotationZ) {
    public HeldItemTransform {
        scale=VrCalibrationData.bounded(scale,.25f,2,1);
        offsetX=VrCalibrationData.bounded(offsetX,-1,1,0); offsetY=VrCalibrationData.bounded(offsetY,-1,1,0); offsetZ=VrCalibrationData.bounded(offsetZ,-1,1,0);
        rotationX=VrCalibrationData.bounded(rotationX,-180,180,0); rotationY=VrCalibrationData.bounded(rotationY,-180,180,0); rotationZ=VrCalibrationData.bounded(rotationZ,-180,180,0);
    }
    public static HeldItemTransform defaults(){return new HeldItemTransform(1,0,0,0,0,0,0);}
    public static HeldItemTransform from(ModelConfigData data){return new HeldItemTransform(data.heldItemScale,data.heldItemOffsetX,data.heldItemOffsetY,data.heldItemOffsetZ,data.heldItemRotationX,data.heldItemRotationY,data.heldItemRotationZ);}
    public void apply(ModelConfigData data){data.heldItemScale=scale;data.heldItemOffsetX=offsetX;data.heldItemOffsetY=offsetY;data.heldItemOffsetZ=offsetZ;data.heldItemRotationX=rotationX;data.heldItemRotationY=rotationY;data.heldItemRotationZ=rotationZ;}
    public float value(int index){return switch(index){case 0->scale;case 1->offsetX;case 2->offsetY;case 3->offsetZ;case 4->rotationX;case 5->rotationY;case 6->rotationZ;default->throw new IndexOutOfBoundsException(index);};}
    public HeldItemTransform with(int index,float value){float[] v={scale,offsetX,offsetY,offsetZ,rotationX,rotationY,rotationZ};v[index]=value;return new HeldItemTransform(v[0],v[1],v[2],v[3],v[4],v[5],v[6]);}
}
