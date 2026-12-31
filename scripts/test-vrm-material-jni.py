"""Exercise the built Java/native ABI with generated VRM0/1 GLB files.

Requires :common:compileJava, a matching native release, Python 3.10 and JDK21.
Example: python scripts/test-vrm-material-jni.py --work-dir build/vrm-jni
Uses -Xcheck:jni, checks direct-buffer boundaries and material-expression reset.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
JAVA = r'''
import com.shiroha.mmdskin.NativeFunc;
import java.nio.*;
import java.nio.file.*;

public class VrmMaterialJniCheck {
    static int checks;
    static void check(boolean value, String message) {
        checks++; if (!value) throw new AssertionError(message);
    }
    static void close(float value, float expected, String message) {
        check(Math.abs(value-expected)<0.0001f,message+": "+value);
    }
    static ByteBuffer buffer(int size) { return ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder()); }
    interface VertexCopy { int copy(ByteBuffer destination, int count); }
    static ByteBuffer sentinel(int size) {
        ByteBuffer data=buffer(size); for(int i=0;i<size;i++)data.put(i,(byte)0x5a); return data;
    }
    static void unchanged(ByteBuffer data,int start,String label) {
        boolean same=true;for(int i=start;i<data.capacity();i++)same&=data.get(i)==(byte)0x5a;
        check(same,label+" left destination unchanged");
    }
    static void checkVertexCopyBoundaries(NativeFunc nf,long model) {
        VertexCopy[] copies={
            (b,n)->nf.CopyOriginalPositionsToBuffer(model,b,n),
            (b,n)->nf.CopyOriginalNormalsToBuffer(model,b,n),
            (b,n)->nf.CopyBoneIndicesToBuffer(model,b,n),
            (b,n)->nf.CopyBoneWeightsToBuffer(model,b,n)};
        String[] names={"positions","normals","bone indices","bone weights"};
        int[] bytesPerVertex={12,12,16,16};
        check(nf.GetOriginalPositions(model)==0,"CPU original positions pointer is null");
        check(nf.GetOriginalNormals(model)==0,"CPU original normals pointer is null");
        check(nf.GetBoneIndices(model)==0,"CPU bone indices pointer is null");
        check(nf.GetBoneWeights(model)==0,"CPU bone weights pointer is null");
        check(nf.GetGpuSkinningDebugInfo(model).contains("not initialized"),"CPU debug query is safe before GPU initialization");
        check(nf.GetPoss(model)!=0&&nf.GetNormals(model)!=0&&nf.GetUVs(model)!=0,"CPU output pointers remain available");
        for(int i=0;i<copies.length;i++) {
            ByteBuffer data=sentinel(128);
            check(copies[i].copy(data,6)==0,"uninitialized CPU "+names[i]+" safely rejected");
            unchanged(data,0,"uninitialized "+names[i]);
        }
        nf.InitGpuSkinningData(model);
        check(!nf.GetGpuSkinningDebugInfo(model).contains("not initialized"),"initialized GPU debug query");
        check(nf.GetOriginalPositions(model)!=0&&nf.GetOriginalNormals(model)!=0,"initialized original pointers");
        check(nf.GetBoneIndices(model)!=0&&nf.GetBoneWeights(model)!=0,"initialized bone pointers");
        for(int i=0;i<copies.length;i++) {
            VertexCopy copy=copies[i];String name=names[i];
            for(int count:new int[]{Integer.MIN_VALUE,-1,0,7,Integer.MAX_VALUE}) {
                ByteBuffer data=sentinel(128);
                check(copy.copy(data,count)==0,name+" rejected source count "+count);unchanged(data,0,name);
            }
            ByteBuffer shortBuffer=sentinel(bytesPerVertex[i]-1);
            check(copy.copy(shortBuffer,1)==0,name+" rejected short destination");unchanged(shortBuffer,0,name);
            check(copy.copy(ByteBuffer.allocate(128),6)==0,name+" rejected heap destination");
            ByteBuffer prefix=sentinel(128);
            check(copy.copy(prefix,1)==1,name+" copied valid prefix");unchanged(prefix,bytesPerVertex[i],name+" prefix tail");
            ByteBuffer complete=sentinel(128);
            check(copy.copy(complete,6)==6,name+" copied all vertices");unchanged(complete,6*bytesPerVertex[i],name+" full tail");
        }
        ByteBuffer uv=sentinel(47);check(nf.CopyRealtimeUVsToBuffer(model,uv)==0,"short UV copy rejected");unchanged(uv,0,"UV");
        check(nf.CopyRealtimeUVsToBuffer(model,ByteBuffer.allocate(48))==0,"heap UV copy rejected");
        check(nf.CopyRealtimeUVsToBuffer(model,buffer(48))==6,"valid UV copy");
        ByteBuffer invalid=sentinel(128);
        check(nf.CopyOriginalPositionsToBuffer(0,invalid,6)==0,"invalid source handle");unchanged(invalid,0,"invalid handle");
    }
    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        NativeFunc nf = new NativeFunc();
        check(!nf.GetVersion().isBlank(),"native version");
        check(nf.GetVrmMaterialJson(0,0).isEmpty(),"invalid model");
        check(!nf.CopyVrmVertexAttributes(0,buffer(8),buffer(16)),"invalid attribute model");
        check(!nf.CopyVrmSubmeshCenters(0,buffer(12)),"invalid center model");
        Path folder=Path.of(args[1]);
        for(int version=0;version<=1;version++) {
            Path file=folder.resolve("material-vrm"+version+".vrm");
            long model=nf.LoadModelVRM(file.toString(),folder.toString(),1);
            check(model!=0,"LoadModelVRM "+version);
            try {
                nf.SetAutoBlinkEnabled(model,false);
                nf.SetEyeTrackingEnabled(model,false);
                nf.SetPhysicsEnabled(model,false);
                check(nf.IsVrmModel(model),"VRM identity");
                check(nf.GetVertexCount(model)==6,"vertex count");
                checkVertexCopyBoundaries(nf,model);
                check(nf.GetMaterialCount(model)==2,"implicit default material");
                check(nf.GetSubMeshCount(model)==2,"submeshes");
                check(nf.GetSubMeshMaterialID(model,1)==1,"default material index");
                check(nf.GetVrmMaterialJson(model,-1).isEmpty(),"negative material");
                check(nf.GetVrmMaterialJson(model,9999).isEmpty(),"large material");
                ByteBuffer uv=buffer(48),color=buffer(96),centers=buffer(24);
                check(nf.CopyVrmVertexAttributes(model,uv,color),"attribute copy");
                close(uv.getFloat(0),.25f,"UV1 U"); close(uv.getFloat(4),.25f,"UV1 V flipped");
                close(uv.getFloat(24),0,"default U");close(uv.getFloat(28),1,"default V flipped");
                close(color.getFloat(4),.5f,"vertex green");close(color.getFloat(12),.75f,"vertex alpha");
                close(color.getFloat(48),1,"default vertex color");
                uv.putFloat(0,123);
                check(!nf.CopyVrmVertexAttributes(model,uv,buffer(4)),"short color buffer rejected");
                close(uv.getFloat(0),123,"failed copy has no partial writes");
                check(!nf.CopyVrmVertexAttributes(model,ByteBuffer.allocate(48),color),"heap buffer rejected");
                check(!nf.CopyVrmVertexAttributes(model,buffer(4),color),"short UV buffer rejected");
                check(nf.CopyVrmSubmeshCenters(model,centers),"center copy");
                close(centers.getFloat(0),version==0?-12.5f/3:12.5f/3,"center basis");
                close(centers.getFloat(4),12.5f/3,"center Y");
                check(!nf.CopyVrmSubmeshCenters(model,buffer(4)),"short center buffer rejected");
                float time=nf.GetVrmMaterialTime(model);
                String base=nf.GetVrmMaterialJson(model,0);
                for(int i=0;i<10;i++)nf.GetVrmMaterialJson(model,0);
                close(nf.GetVrmMaterialTime(model),time,"reads do not advance time");
                nf.UpdateModel(model,.125f);
                close(nf.GetVrmMaterialTime(model),time+.125f,"simulation advances once");
                Files.writeString(folder.resolve("vrm"+version+"-base.json"),base);
                Files.writeString(folder.resolve("vrm"+version+"-default.json"),nf.GetVrmMaterialJson(model,1));
                check(nf.SetMorphWeightByName(model,"glow",1),"material-only expression registered");
                nf.UpdateModel(model,0);
                Files.writeString(folder.resolve("vrm"+version+"-glow.json"),nf.GetVrmMaterialJson(model,0));
                check(nf.SetMorphWeightByName(model,"glow",0),"release material expression");
                nf.UpdateModel(model,0);
                check(base.equals(nf.GetVrmMaterialJson(model,0)),"expression returns to original material");
                check(nf.SetMorphWeightByName(model,"uv",1),"UV-only expression registered");
                nf.UpdateModel(model,0);
                Files.writeString(folder.resolve("vrm"+version+"-uv.json"),nf.GetVrmMaterialJson(model,0));
            } finally { nf.DeleteModel(model); }
            check(nf.GetVrmMaterialJson(model,0).isEmpty(),"deleted handle rejected");
        }
        System.out.println("Java JNI checks passed: "+checks);
    }
}
'''


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--work-dir', type=Path, required=True)
    parser.add_argument('--java-home', type=Path, default=Path(os.environ.get('JAVA_HOME', r'C:\Program Files\Java\jdk-21')))
    parser.add_argument('--library', type=Path, default=ROOT / 'rust_engine/target/release/mmd_engine.dll')
    args = parser.parse_args()
    work = args.work_dir.resolve()
    work.mkdir(parents=True, exist_ok=True)
    subprocess.run([sys.executable, str(ROOT / 'scripts/generate-vrm-material-fixtures.py'), str(work)], check=True)
    source = work / 'VrmMaterialJniCheck.java'
    source.write_text(JAVA, encoding='utf-8')
    classes = ROOT / 'common/build/classes/java/main'
    subprocess.run([str(args.java_home / 'bin/javac'), '-cp', str(classes), '-d', str(work), str(source)], check=True)
    subprocess.run([str(args.java_home / 'bin/java'), '-Xcheck:jni', '-cp', os.pathsep.join([str(classes), str(work)]),
                    'VrmMaterialJniCheck', str(args.library.resolve()), str(work)], check=True)
    checks = 0

    def check(value):
        nonlocal checks
        checks += 1
        assert value, f'JSON contract check {checks} failed'

    for version in (0, 1):
        read = lambda suffix: json.loads((work / f'vrm{version}-{suffix}.json').read_text())
        base, default, glow, uv = (read(kind) for kind in ('base', 'default', 'glow', 'uv'))
        check(base['version'] == 1 and base['kind'] == 'mtoon')
        check(base['hasExpressions'])
        check(base['alphaMode'] == ('BLEND' if version == 0 else 'MASK'))
        check(base['transparentWithZWrite'] == (version == 0))
        check(abs(base['emissive'][2] - (2 if version == 0 else .75)) < .00001)
        check(base['emissiveStrength'] == (1 if version == 0 else 2))
        check(abs(base['baseColor'][0] - (.21404114 if version == 0 else .8)) < .00001)
        check(abs(base['outlineWidth'] - .002) < .000001)
        textures = base['textures']
        check(textures['baseColor']['image'] == textures['emissive']['image'])
        check(textures['baseColor']['wrapS'] == 33071 and textures['emissive']['wrapS'] == 10497)
        check(Path(textures['emissive']['path']).is_file())
        check(default['kind'] == 'pbr' and not default['textures'])
        check(glow['emissive'] == [1, .25, .5])
        check(uv['textures']['baseColor']['scale'] == [2, 1])
        check(uv['textures']['baseColor']['offset'] == [.25, -.5 if version == 0 else .5])
    print(f'Python JSON contract checks passed: {checks}')


if __name__ == '__main__':
    main()
