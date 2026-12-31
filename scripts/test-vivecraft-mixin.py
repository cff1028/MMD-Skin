"""Run real Mixin transformations without starting Minecraft or touching instances.

Requires JDK 21, Python 3.10+, Mixin 0.8.7, MixinExtras, and ASM 9.8 jars. Pass --asm once
for each ASM module (asm, asm-tree, asm-commons, asm-util, asm-analysis).
Inputs: --desktop-vivecraft JAR, repeated --quest-vivecraft JAR, and either
repeated --mmdskin-jar JAR or --source-root PROJECT (both Fabric/NeoForge).
Optional --old-mmdskin-jar reproduces the failure from the previous release;
otherwise an equivalent minimal require=0 HEAD injector is generated.
Only the supplied output directory is written. Target class bodies come from
the actual Vivecraft JARs, not generated substitutes. They are transformed as
ASM trees so Minecraft and native OpenXR classes never need to execute.
"""
from __future__ import annotations
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import zipfile

SERVICE = r'''
package regression;
import java.io.*;
import java.net.*;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.spongepowered.asm.service.*;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.launch.platform.container.*;
public class HeadlessService extends MixinServiceAbstract implements IClassProvider, IClassBytecodeProvider {
    public static final Map<String,byte[]> BYTES = new HashMap<>();
    public String getName() { return "VivecraftRegression"; }
    public boolean isValid() { return true; }
    public MixinEnvironment.Phase getInitialPhase() { return MixinEnvironment.Phase.DEFAULT; }
    public IClassProvider getClassProvider() { return this; }
    public IClassBytecodeProvider getBytecodeProvider() { return this; }
    public ITransformerProvider getTransformerProvider() { return null; }
    public IClassTracker getClassTracker() { return null; }
    public IMixinAuditTrail getAuditTrail() { return null; }
    public Collection<String> getPlatformAgents() { return List.of(); }
    public IContainerHandle getPrimaryContainer() { return new ContainerHandleVirtual("regression"); }
    public InputStream getResourceAsStream(String name) { return getClass().getClassLoader().getResourceAsStream(name); }
    public URL[] getClassPath() { return new URL[0]; }
    public Class<?> findClass(String name) throws ClassNotFoundException { return findClass(name, false); }
    public Class<?> findClass(String name, boolean init) throws ClassNotFoundException { return Class.forName(name,init,getClass().getClassLoader()); }
    public Class<?> findAgentClass(String name, boolean init) throws ClassNotFoundException { return findClass(name,init); }
    public ClassNode getClassNode(String name) throws ClassNotFoundException, IOException { return getClassNode(name,false,ClassReader.EXPAND_FRAMES); }
    public ClassNode getClassNode(String name, boolean run) throws ClassNotFoundException, IOException { return getClassNode(name,run,ClassReader.EXPAND_FRAMES); }
    public ClassNode getClassNode(String name, boolean run, int flags) throws ClassNotFoundException, IOException {
        String key=name.replace('.','/'); byte[] bytes=BYTES.get(key);
        if (bytes==null) try(InputStream in=getResourceAsStream(key+".class")) { if(in!=null)bytes=in.readAllBytes(); }
        if (bytes==null) throw new ClassNotFoundException(name);
        ClassNode node=new ClassNode(); new ClassReader(bytes).accept(node,flags); return node;
    }
}
'''

PROPERTIES = r'''
package regression;
import java.util.*;
import org.spongepowered.asm.service.*;
public class Properties implements IGlobalPropertyService {
    private record Key(String name) implements IPropertyKey {}
    private final Map<IPropertyKey,Object> values=new HashMap<>();
    public IPropertyKey resolveKey(String name) { return new Key(name); }
    @SuppressWarnings("unchecked") public <T>T getProperty(IPropertyKey key) { return (T)values.get(key); }
    public void setProperty(IPropertyKey key,Object value) { values.put(key,value); }
    public <T>T getProperty(IPropertyKey key,T fallback) { T value=getProperty(key); return value==null?fallback:value; }
    public String getPropertyString(IPropertyKey key,String fallback) { Object value=values.get(key);return value==null?fallback:value.toString(); }
}
'''

OLD = r'''
package regression.mixins;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Pseudo @Mixin(targets="org.vivecraft.client_vr.provider.MCVR",remap=false)
public abstract class OldInputMixin {
    @Inject(method="processInputs()V",at=@At("HEAD"),require=0,remap=false)
    private void regression$oldInput(CallbackInfo ci) {}
}
'''

DRIVER = r'''
package regression;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
public class Regression {
    static final String BASE="org.vivecraft.client_vr.provider.MCVR";
    static final String XR="org.vivecraft.client_vr.provider.openxr.MCOpenXR";
    static void loadJar(String path) throws Exception {
        try(JarFile jar=new JarFile(path)) {
            var entries=jar.entries();
            while(entries.hasMoreElements()) {
                var entry=entries.nextElement();
                if(entry.getName().endsWith(".class"))try(InputStream in=jar.getInputStream(entry)) {
                    HeadlessService.BYTES.put(entry.getName().substring(0,entry.getName().length()-6),in.readAllBytes());
                }
                // Optional APIs are bundled by Vivecraft, not installed on the test VM.
                if(entry.getName().endsWith(".jar"))try(var nested=new JarInputStream(jar.getInputStream(entry))) {
                    for(var child=nested.getNextJarEntry();child!=null;child=nested.getNextJarEntry())
                        if(child.getName().endsWith(".class"))HeadlessService.BYTES.put(child.getName().substring(0,child.getName().length()-6),nested.readAllBytes());
                }
            }
        }
    }
    static void require(boolean value,String message) { if(!value)throw new AssertionError(message); }
    static MethodNode method(ClassNode node,String name,String desc) {
        return node.methods.stream().filter(m->m.name.equals(name)&&m.desc.equals(desc)).findFirst().orElseThrow();
    }
    static List<MethodInsnNode> calls(MethodNode method) {
        List<MethodInsnNode> result=new ArrayList<>();
        for(var insn:method.instructions)if(insn instanceof MethodInsnNode call)result.add(call);
        return result;
    }
    static MethodInsnNode uniqueCall(MethodNode method,String fragment) {
        var found=calls(method).stream().filter(c->c.name.contains(fragment)).toList();
        require(found.size()==1,"Expected exactly one "+fragment+" call in "+method.name+", got "+found.size());return found.getFirst();
    }
    static void checkOriginal(ClassNode base, boolean desktop) {
        var inputs=method(base,"processInputs","()V");
        if(desktop)require((inputs.access&Opcodes.ACC_ABSTRACT)!=0&&inputs.instructions.size()==0,"Desktop processInputs must be abstract with no code");
    }
    public static void main(String[] args)throws Exception {
        boolean old=args[0].equals("old"),desktop=args[1].equals("desktop");
        loadJar(args[2]);
        if(!args[3].equals("-"))loadJar(args[3]);
        var service=new HeadlessService();
        var base=service.getClassNode(BASE);
        checkOriginal(base,desktop);
        require(HeadlessService.BYTES.containsKey(XR.replace('.','/'))!=desktop,"Unexpected OpenXR presence");
        MixinBootstrap.init();
        var environment=MixinEnvironment.getDefaultEnvironment();environment.setSide(MixinEnvironment.Side.CLIENT);
        require(environment.getVersion().equals("0.8.7"),"Expected Mixin 0.8.7");
        Mixins.addConfiguration(args[4]);
        var constructor=Class.forName("org.spongepowered.asm.mixin.transformer.MixinTransformer").getDeclaredConstructor();
        constructor.setAccessible(true);var transformer=(IMixinTransformer)constructor.newInstance();
        Class.forName("com.llamalad7.mixinextras.MixinExtrasBootstrap").getMethod("init").invoke(null);
        try {
            require(transformer.transformClass(environment,BASE,base),"Base class was not transformed");
            if(old)throw new AssertionError("Old abstract HEAD injection unexpectedly succeeded");
        }catch(Throwable failure) {
            if(!old)throw failure;
            StringWriter trace=new StringWriter();failure.printStackTrace(new PrintWriter(trace));
            require(trace.toString().contains("NullPointerException")&&trace.toString().contains("Injector.findTargetNodes"),"Did not reproduce abstract HEAD injector failure: "+trace);
            System.out.println("PASS old hook reproduces Mixin Injector.findTargetNodes NullPointerException on real desktop MCVR");
            Files.writeString(Path.of(args[5],"old-failure.txt"),trace.toString());return;
        }
        uniqueCall(method(base,"processBindings","()V"),"captureWorldToolInput");
        checkOriginal(base,desktop);
        if(desktop) {
            require(base.methods.stream().noneMatch(m->m.name.contains("sampleProviderActions")),"OpenXR callback leaked onto desktop base");
            System.out.println("PASS desktop: real MCVR transformed; abstract processInputs preserved; missing @Pseudo MCOpenXR skipped");
        }else {
            var xr=service.getClassNode(XR);
            var beforePoll=method(xr,"poll","(J)V");
            uniqueCall(beforePoll,"processInputs");
            require(transformer.transformClass(environment,XR,xr),"OpenXR class was not transformed");
            var loadActions=method(xr,"loadActionHandles","()V");
            var registration=uniqueCall(loadActions,"createPhysicalActions");
            require(calls(loadActions).getLast()==registration,"Physical action registration must run after existing handles");
            var loadBindings=method(xr,"loadDefaultBindings","()V");
            var wrapper=uniqueCall(loadBindings,"appendPhysicalBindings");
            var attach=uniqueCall(loadBindings,"xrAttachSessionActionSets");
            require(loadBindings.instructions.indexOf(wrapper)<loadBindings.instructions.indexOf(attach),"Physical bindings must be suggested before session attachment");
            require(calls(loadBindings).stream().noneMatch(c->c.name.equals("xrSuggestInteractionProfileBindings")),"Native suggest call bypasses wrapper");
            var poll=method(xr,"poll","(J)V");
            var sample=uniqueCall(poll,"sampleProviderActions");
            var inputs=uniqueCall(poll,"processInputs");
            var pose=uniqueCall(poll,"updatePose");
            require(poll.instructions.indexOf(pose)<poll.instructions.indexOf(sample)&&poll.instructions.indexOf(sample)<poll.instructions.indexOf(inputs),"Wrong sample timing");
            var destroy=method(xr,"destroy","()V");
            var reset=uniqueCall(destroy,"resetProviderActions");
            var originalCalls=calls(destroy).stream().filter(c->!c.name.contains("resetProviderActions")&&!c.owner.equals("org/spongepowered/asm/mixin/injection/callback/CallbackInfo")).toList();
            require(originalCalls.isEmpty()||destroy.instructions.indexOf(reset)<destroy.instructions.indexOf(originalCalls.getFirst()),"Destroy reset is not at HEAD");
            System.out.println("PASS Quest: real MCOpenXR transformed; physical actions at load handles RETURN; coerced suggest wrapper before attach; one sample after updatePose and before processInputs; reset at destroy HEAD");
            ClassWriter writer=new ClassWriter(0);xr.accept(writer);Files.write(Path.of(args[5],"MCOpenXR-transformed.class"),writer.toByteArray());
        }
        ClassWriter writer=new ClassWriter(0);base.accept(writer);Files.write(Path.of(args[5],"MCVR-transformed.class"),writer.toByteArray());
    }
}
'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jdk', type=Path, required=True)
    parser.add_argument('--mixin', type=Path, required=True)
    parser.add_argument('--mixin-extras', type=Path, required=True)
    parser.add_argument('--asm', type=Path, action='append', required=True)
    parser.add_argument('--desktop-vivecraft', type=Path, required=True)
    parser.add_argument('--quest-vivecraft', type=Path, action='append', required=True)
    parser.add_argument('--mmdskin-jar', type=Path, action='append', default=[])
    parser.add_argument('--old-mmdskin-jar', type=Path)
    parser.add_argument('--source-root', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if not args.mmdskin_jar and not args.source_root:
        parser.error('Pass --mmdskin-jar or --source-root')
    output=args.output.resolve();output.mkdir(parents=True,exist_ok=True)
    sources=output/'sources';classes=output/'classes';classes.mkdir(exist_ok=True)
    java_sources=[]
    for filename, text in [('regression/HeadlessService.java', SERVICE),('regression/Properties.java',PROPERTIES),('regression/Regression.java',DRIVER),('regression/mixins/OldInputMixin.java',OLD)]:
        file=sources/filename;file.parent.mkdir(parents=True,exist_ok=True);file.write_text(text,encoding='utf-8');java_sources.append(file)
    source_platforms=[]
    if args.source_root:
        for platform in ('fabric','neoforge'):
            for name in ('VivecraftMCVRMixin','VivecraftOpenXRInputMixin'):
                java_sources.append(args.source_root/platform/'src/main/java/com/shiroha/mmdskin/mixin'/platform/'compat'/f'{name}.java')
            source_platforms.append((platform,'-'))
        helpers={'VivecraftActionInput':'public static void poll(Object o) {} public static void reset() {}','OpenXrPhysicalInput':'public static void register(Object o) {} public static void reset() {} public static int suggestBindings(Object o,Object s,java.util.function.IntSupplier call) { return call.getAsInt(); }','VivecraftMirrorInput':'public static void refreshPriorities() {}','VrCalibrationController':'public static void tick() {}','mirror/VrMirrorController':'public static void updateInteraction() {}'}
        for name,body in helpers.items():
            package='com.shiroha.mmdskin.compat.vr'+('.mirror' if '/' in name else '')
            file=sources/'com/shiroha/mmdskin/compat/vr'/f'{name}.java';file.parent.mkdir(parents=True,exist_ok=True)
            file.write_text(f'package {package}; public class {name.split("/")[-1]} {{ {body} }}',encoding='utf-8');java_sources.append(file)
    classpath=os.pathsep.join(str(p.resolve()) for p in [classes,args.mixin,args.mixin_extras,*args.asm])
    suffix='.exe' if os.name=='nt' else ''
    subprocess.run([str(args.jdk/'bin'/('javac'+suffix)),'--release','21','-encoding','UTF-8','-proc:none','-cp',classpath,'-d',str(classes),*[str(p) for p in java_sources]],check=True)
    services=classes/'META-INF/services';services.mkdir(parents=True,exist_ok=True)
    (services/'org.spongepowered.asm.service.IMixinService').write_text('regression.HeadlessService\n')
    (services/'org.spongepowered.asm.service.IGlobalPropertyService').write_text('regression.Properties\n')
    def config(name,package,mixins):
        (classes/name).write_text(json.dumps({'required':True,'minVersion':'0.8.7','compatibilityLevel':'JAVA_21','package':package,'mixins':mixins,'injectors':{'defaultRequire':1}}))
    config('old.json','regression.mixins',['OldInputMixin'])
    mods=source_platforms
    for jar in args.mmdskin_jar:
        with zipfile.ZipFile(jar) as archive:
            platforms=[p for p in ('fabric','neoforge') if f'com/shiroha/mmdskin/mixin/{p}/compat/VivecraftOpenXRInputMixin.class' in archive.namelist()]
            for platform in platforms:
                registration=json.loads(archive.read(f'mmdskin-{platform}.mixins.json'))
                registered=registration.get('client',[])+registration.get('mixins',[])
                for name in ('compat.VivecraftMCVRMixin','compat.VivecraftOpenXRInputMixin'):
                    if name not in registered:raise RuntimeError(f'{name} is not registered in {jar}')
        if len(platforms)!=1:raise RuntimeError(f'Expected one new OpenXR input mixin in {jar}')
        mods.append((platforms[0],str(jar.resolve())))
    for platform,_ in mods:config(platform+'.json',f'com.shiroha.mmdskin.mixin.{platform}.compat',['VivecraftMCVRMixin','VivecraftOpenXRInputMixin'])
    old_mod='-'
    if args.old_mmdskin_jar:
        with zipfile.ZipFile(args.old_mmdskin_jar) as archive:
            old_platforms=[p for p in ('fabric','neoforge') if f'com/shiroha/mmdskin/mixin/{p}/compat/VivecraftMCVRMixin.class' in archive.namelist()]
        if len(old_platforms)!=1:raise RuntimeError('Could not identify the previous MMD Skin platform')
        config('old.json',f'com.shiroha.mmdskin.mixin.{old_platforms[0]}.compat',['VivecraftMCVRMixin'])
        old_mod=str(args.old_mmdskin_jar.resolve())
    cases=[('old-desktop','old','desktop',args.desktop_vivecraft,old_mod,'old.json')]
    for i,(platform,mod) in enumerate(mods):
        cases.append((f'{platform}-{i}-desktop','new','desktop',args.desktop_vivecraft,mod,platform+'.json'))
        for n,quest in enumerate(args.quest_vivecraft):cases.append((f'{platform}-{i}-quest-{n+1}','new','quest',quest,mod,platform+'.json'))
    report=[]
    for label,mode,kind,vivecraft,mod,configuration in cases:
        result_dir=output/label;result_dir.mkdir(exist_ok=True)
        command=[str(args.jdk/'bin'/('java'+suffix)),'-cp',classpath,'regression.Regression',mode,kind,str(vivecraft.resolve()),mod,configuration,str(result_dir)]
        result=subprocess.run(command,cwd=output,text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,encoding='utf-8',errors='replace')
        (result_dir/'output.txt').write_text(result.stdout,encoding='utf-8')
        print(label, 'PASS' if result.returncode==0 else 'FAIL')
        print('\n'.join(line for line in result.stdout.splitlines() if line.startswith('PASS ')))
        report.append({'case':label,'exit_code':result.returncode,'vivecraft':str(vivecraft.resolve()),'vivecraft_sha256':hashlib.sha256(vivecraft.read_bytes()).hexdigest(),'mmdskin':mod,'mmdskin_sha256':hashlib.sha256(Path(mod).read_bytes()).hexdigest() if mod!='-' else None})
        if result.returncode:print(result.stdout)
    (output/'results.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
    (output/'dependencies.json').write_text(json.dumps([{'path':str(p.resolve()),'sha256':hashlib.sha256(p.read_bytes()).hexdigest()} for p in [args.mixin,args.mixin_extras,*args.asm]],indent=2),encoding='utf-8')
    if any(case['exit_code'] for case in report):raise SystemExit(1)


if __name__=='__main__':main()
