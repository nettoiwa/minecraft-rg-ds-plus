/* SPDX-License-Identifier: MIT */
package rgds.render;

import java.util.Iterator;
import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** ASM bytecode transformer implementing RGDS Render optimizations on 1.7.10 SRG classes. */
@SuppressWarnings({"unchecked", "rawtypes"})
public final class RgdsRenderTransformer implements IClassTransformer, Opcodes {
    public static final boolean SPLASH_FIX = Boolean.parseBoolean(System.getProperty("rgds.render.splashFix", "true"));
    public static final boolean NO_FLUSH = Boolean.parseBoolean(System.getProperty("rgds.render.noFlush", "true"));

    @Override
    public byte[] transform(String name, String transformedName, byte[] basicClass) {
        if (basicClass == null) return null;
        if ("cpw.mods.fml.client.SplashProgress".equals(transformedName)) {
            return transformSplash(basicClass);
        }
        if ("net.minecraft.client.Minecraft".equals(transformedName)) {
            return transformMinecraft(basicClass);
        }
        if ("net.minecraft.client.renderer.EntityRenderer".equals(transformedName)) {
            return transformEntityRenderer(basicClass);
        }
        if ("net.minecraft.client.particle.EffectRenderer".equals(transformedName)) {
            return transformEffectRenderer(basicClass);
        }
        if ("net.minecraft.client.renderer.Tessellator".equals(transformedName)) {
            return transformTessellator(basicClass);
        }
        if ("net.minecraft.client.renderer.WorldRenderer".equals(transformedName)) {
            return transformWorldRenderer(basicClass);
        }
        if ("net.minecraft.client.renderer.RenderGlobal".equals(transformedName)) {
            return transformRenderGlobal(basicClass);
        }
        if ("net.minecraft.client.renderer.entity.RenderManager".equals(transformedName)) {
            return transformRenderManager(basicClass);
        }
        if ("net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher".equals(transformedName)) {
            return transformTileEntityDispatcher(basicClass);
        }
        if ("net.minecraft.client.renderer.entity.Render".equals(transformedName)) {
            return transformEntityRender(basicClass);
        }
        if ("net.minecraft.util.ScreenShotHelper".equals(transformedName)) {
            return transformScreenShotHelper(basicClass);
        }
        return transformChunkSubsystem(transformedName, basicClass);
    }

    private static byte[] transformChunkSubsystem(String cls, byte[] bytes) {
        if ("net.minecraft.world.gen.NoiseGeneratorImproved".equals(cls)) {
            return transformNoiseImproved(bytes);
        }
        if ("net.minecraft.world.storage.ThreadedFileIOBase".equals(cls)) {
            return transformThreadedFileIO(bytes);
        }
        if ("net.minecraft.world.chunk.storage.RegionFile".equals(cls)) {
            return transformRegionFile(bytes);
        }
        if ("net.minecraft.nbt.CompressedStreamTools".equals(cls)) {
            return RgdsProfiler.ENABLED
                ? wrapMethods(bytes, "func_74794_a", "(Ljava/io/DataInputStream;)Lnet/minecraft/nbt/NBTTagCompound;", RgdsChunkProfiler.NBT_READ)
                : bytes;
        }
        if ("net.minecraft.world.chunk.storage.AnvilChunkLoader".equals(cls)) {
            return transformAnvilChunkLoader(bytes);
        }
        if ("net.minecraft.world.gen.ChunkProviderGenerate".equals(cls)) {
            return transformChunkProviderGenerate(bytes);
        }
        if ("net.minecraft.world.chunk.Chunk".equals(cls)) {
            return transformChunk(bytes);
        }
        if ("net.minecraft.world.chunk.storage.ExtendedBlockStorage".equals(cls)) {
            return transformExtendedBlockStorage(bytes);
        }
        if ("net.minecraft.world.World".equals(cls)) {
            return transformWorld(bytes);
        }
        if ("net.minecraft.server.MinecraftServer".equals(cls)) {
            return transformMinecraftServer(bytes);
        }
        if ("net.minecraft.client.audio.SoundHandler".equals(cls)) {
            return transformSoundHandler(bytes);
        }
        if ("net.minecraft.world.gen.ChunkProviderServer".equals(cls)) {
            return transformChunkProviderServer(bytes);
        }
        if ("net.minecraft.server.management.PlayerManager".equals(cls)) {
            return transformPlayerManager(bytes);
        }
        if ("net.minecraft.network.play.server.S26PacketMapChunkBulk".equals(cls)) {
            return transformS26Packet(bytes);
        }
        if ("net.minecraft.network.play.server.S21PacketChunkData".equals(cls)) {
            return transformS21Packet(bytes);
        }
        if ("net.minecraft.block.Block".equals(cls)) {
            return transformBlock(bytes);
        }
        if ("net.minecraft.client.renderer.RenderBlocks".equals(cls)) {
            return transformRenderBlocks(bytes);
        }
        if ("net.minecraft.world.ChunkCache".equals(cls)) {
            return transformChunkCache(bytes);
        }
        return bytes;
    }

    private static byte[] transformMinecraftServer(byte[] bytes) {
        ClassNode cn = read(bytes);
        boolean modified = false;
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if (RgdsStartupOptimizer.FAST_SPAWN_LOAD
                    && "func_71222_d".equals(mn.name) && "()V".equals(mn.desc)) {
                int patched = 0;
                for (AbstractInsnNode n = mn.instructions.getFirst(); n != null; n = n.getNext()) {
                    if (n.getOpcode() == SIPUSH && n instanceof IntInsnNode) {
                        IntInsnNode ii = (IntInsnNode) n;
                        if (ii.operand == 192) {
                            ii.operand = 96;
                            patched++;
                        } else if (ii.operand == -192) {
                            ii.operand = -96;
                            patched++;
                        } else if (ii.operand == 625) {
                            ii.operand = 169;
                            patched++;
                        }
                    }
                }
                if (patched > 0) {
                    modified = true;
                    System.out.println("[RGDS Startup] Patched MinecraftServer.func_71222_d spawn radius 192->96 (169 chunks, " + patched + " consts)");
                }
            }
            if (RgdsProfiler.ENABLED && "func_71217_p".equals(mn.name) && "()V".equals(mn.desc)) {
                wrapMethodTiming(mn, RgdsChunkProfiler.SRV_TICK);
                modified = true;
            }
        }
        return modified ? write(cn) : bytes;
    }

    private static byte[] transformSoundHandler(byte[] bytes) {
        if (!RgdsStartupOptimizer.SKIP_DOUBLE_SOUND) return bytes;
        ClassNode cn = read(bytes);
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("func_110549_a".equals(mn.name)
                    && "(Lnet/minecraft/client/resources/IResourceManager;)V".equals(mn.desc)) {
                InsnList pre = new InsnList();
                LabelNode cont = new LabelNode();
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsStartupOptimizer",
                    "shouldSkipFirstSoundReload", "()Z", false));
                pre.add(new JumpInsnNode(IFEQ, cont));
                pre.add(new InsnNode(RETURN));
                pre.add(cont);
                mn.instructions.insert(pre);
                System.out.println("[RGDS Startup] Hooked SoundHandler.func_110549_a (skip double OpenAL init)");
                return write(cn);
            }
        }
        return bytes;
    }

    private static byte[] transformNoiseImproved(byte[] bytes) {
        if (!RgdsWorldGen.NATIVE_NOISE) return bytes;
        ClassNode cn = read(bytes);
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("func_76308_a".equals(mn.name) && "([DDDDIIIDDDD)V".equals(mn.desc)) {
                InsnList pre = new InsnList();
                LabelNode fallback = new LabelNode();
                pre.add(new VarInsnNode(ALOAD, 1));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, "net/minecraft/world/gen/NoiseGeneratorImproved", "field_76312_d", "[I"));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, "net/minecraft/world/gen/NoiseGeneratorImproved", "field_76315_a", "D"));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, "net/minecraft/world/gen/NoiseGeneratorImproved", "field_76313_b", "D"));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, "net/minecraft/world/gen/NoiseGeneratorImproved", "field_76314_c", "D"));
                pre.add(new VarInsnNode(DLOAD, 2));
                pre.add(new VarInsnNode(DLOAD, 4));
                pre.add(new VarInsnNode(DLOAD, 6));
                pre.add(new VarInsnNode(ILOAD, 8));
                pre.add(new VarInsnNode(ILOAD, 9));
                pre.add(new VarInsnNode(ILOAD, 10));
                pre.add(new VarInsnNode(DLOAD, 11));
                pre.add(new VarInsnNode(DLOAD, 13));
                pre.add(new VarInsnNode(DLOAD, 15));
                pre.add(new VarInsnNode(DLOAD, 17));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsWorldGen", "populateNoiseNative",
                                           "([D[IDDDDDDIIIDDDD)Z", false));
                pre.add(new JumpInsnNode(IFEQ, fallback));
                pre.add(new InsnNode(RETURN));
                pre.add(fallback);
                mn.instructions.insert(pre);
                System.out.println("[RGDS Render] Hooked NoiseGeneratorImproved.func_76308_a (ARM64 native noise)");
            }
        }
        return write(cn);
    }

    private static byte[] transformThreadedFileIO(byte[] bytes) {
        if (!RgdsWorldGen.FAST_IO) return bytes;
        ClassNode cn = read(bytes);
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("func_75736_b".equals(mn.name) && "()V".equals(mn.desc)) {
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof LdcInsnNode && Long.valueOf(10L).equals(((LdcInsnNode) insn).cst)) {
                        AbstractInsnNode next = insn.getNext();
                        if (next instanceof MethodInsnNode
                            && "java/lang/Thread".equals(((MethodInsnNode) next).owner)
                            && "sleep".equals(((MethodInsnNode) next).name)) {
                            ((LdcInsnNode) insn).cst = Long.valueOf(RgdsWorldGen.IO_SLEEP_MS);
                            System.out.println("[RGDS Render] Reduced ThreadedFileIOBase sleep from 10ms to " + RgdsWorldGen.IO_SLEEP_MS + "ms");
                            break;
                        }
                    }
                }
            }
        }
        return write(cn);
    }

    private static byte[] transformRegionFile(byte[] bytes) {
        ClassNode cn = read(bytes);
        boolean mod = false;
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if (RgdsProfiler.ENABLED && "func_76704_a".equals(mn.name) && "(II)Ljava/io/DataInputStream;".equals(mn.desc)) {
                wrapMethodTiming(mn, RgdsChunkProfiler.IO_READ);
                mod = true;
            } else if (RgdsWorldGen.FAST_IO && "func_76710_b".equals(mn.name) && "(II)Ljava/io/DataOutputStream;".equals(mn.desc)) {
                // Replace `new DataOutputStream(new DeflaterOutputStream(new ChunkBuffer(...)))`
                // with `RgdsWorldGen.createFastDeflateStream(new ChunkBuffer(...))` (zlib BEST_SPEED level 1).
                AbstractInsnNode newDos = null, dupDos = null, newDef = null, dupDef = null;
                AbstractInsnNode initDef = null, initDos = null;
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof TypeInsnNode && insn.getOpcode() == NEW) {
                        String d = ((TypeInsnNode) insn).desc;
                        if ("java/io/DataOutputStream".equals(d)) {
                            newDos = insn;
                            if (insn.getNext() != null && insn.getNext().getOpcode() == DUP) dupDos = insn.getNext();
                        } else if ("java/util/zip/DeflaterOutputStream".equals(d)) {
                            newDef = insn;
                            if (insn.getNext() != null && insn.getNext().getOpcode() == DUP) dupDef = insn.getNext();
                        }
                    } else if (insn instanceof MethodInsnNode && insn.getOpcode() == INVOKESPECIAL) {
                        MethodInsnNode m = (MethodInsnNode) insn;
                        if ("java/util/zip/DeflaterOutputStream".equals(m.owner) && "<init>".equals(m.name)) {
                            initDef = insn;
                        } else if ("java/io/DataOutputStream".equals(m.owner) && "<init>".equals(m.name)) {
                            initDos = insn;
                        }
                    }
                }
                if (newDos != null && dupDos != null && newDef != null && dupDef != null && initDef != null && initDos != null) {
                    mn.instructions.remove(newDos);
                    mn.instructions.remove(dupDos);
                    mn.instructions.remove(newDef);
                    mn.instructions.remove(dupDef);
                    mn.instructions.remove(initDef);
                    mn.instructions.set(initDos, new MethodInsnNode(
                        INVOKESTATIC, "rgds/render/RgdsWorldGen", "createFastDeflateStream",
                        "(Ljava/io/OutputStream;)Ljava/io/DataOutputStream;", false));
                    mod = true;
                    System.out.println("[RGDS Render] Enabled zlib BEST_SPEED (level 1) in RegionFile.func_76710_b");
                }
            }
        }
        return mod ? write(cn) : bytes;
    }

    private static byte[] transformAnvilChunkLoader(byte[] bytes) {
        ClassNode cn = read(bytes);
        boolean mod = false;
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if (RgdsServerChunkPacer.PREFETCH) {
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof MethodInsnNode && insn.getOpcode() == INVOKESTATIC) {
                        MethodInsnNode m = (MethodInsnNode) insn;
                        if ("net/minecraft/world/chunk/storage/RegionFileCache".equals(m.owner)
                            && "func_76549_c".equals(m.name)
                            && "(Ljava/io/File;II)Ljava/io/DataInputStream;".equals(m.desc)) {
                            m.owner = "rgds/render/RgdsServerChunkPacer";
                            m.name = "getChunkInputStream";
                            mod = true;
                        }
                    }
                }
                if ("func_75816_a".equals(mn.name)
                    && "(Lnet/minecraft/world/World;Lnet/minecraft/world/chunk/Chunk;)V".equals(mn.desc)) {
                    InsnList inv = new InsnList();
                    inv.add(new VarInsnNode(ALOAD, 0));
                    inv.add(new VarInsnNode(ALOAD, 2));
                    inv.add(new FieldInsnNode(GETFIELD, "net/minecraft/world/chunk/Chunk", "field_76635_g", "I"));
                    inv.add(new VarInsnNode(ALOAD, 2));
                    inv.add(new FieldInsnNode(GETFIELD, "net/minecraft/world/chunk/Chunk", "field_76647_h", "I"));
                    inv.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsServerChunkPacer",
                                               "onChunkSaved", "(Ljava/lang/Object;II)V", false));
                    mn.instructions.insert(inv);
                    mod = true;
                }
            }
            if (RgdsProfiler.ENABLED) {
                if ("func_75823_a".equals(mn.name) && "(Lnet/minecraft/world/World;Lnet/minecraft/nbt/NBTTagCompound;)Lnet/minecraft/world/chunk/Chunk;".equals(mn.desc)) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.NBT_CHUNK);
                    mod = true;
                } else if (("func_75816_a".equals(mn.name) && "(Lnet/minecraft/world/World;Lnet/minecraft/world/chunk/Chunk;)V".equals(mn.desc))
                           || ("func_75818_b".equals(mn.name) && "()V".equals(mn.desc))) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.IO_SAVE);
                    mod = true;
                }
            }
        }
        return mod ? write(cn) : bytes;
    }

    private static byte[] transformChunkProviderGenerate(byte[] bytes) {
        ClassNode cn = read(bytes);
        boolean mod = false;
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if (RgdsWorldGen.REUSE_GEN_BUFFERS && "func_73154_d".equals(mn.name)
                && "(II)Lnet/minecraft/world/chunk/Chunk;".equals(mn.desc)) {
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof LdcInsnNode && Integer.valueOf(65536).equals(((LdcInsnNode) insn).cst)) {
                        AbstractInsnNode next = insn.getNext();
                        if (next instanceof TypeInsnNode && next.getOpcode() == ANEWARRAY
                            && "net/minecraft/block/Block".equals(((TypeInsnNode) next).desc)) {
                            InsnList rep = new InsnList();
                            rep.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsWorldGen",
                                                       "borrowBlockBuffer", "()[Ljava/lang/Object;", false));
                            rep.add(new TypeInsnNode(CHECKCAST, "[Lnet/minecraft/block/Block;"));
                            mn.instructions.insertBefore(insn, rep);
                            mn.instructions.remove(insn);
                            mn.instructions.remove(next);
                            mod = true;
                            break;
                        }
                    }
                }
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof LdcInsnNode && Integer.valueOf(65536).equals(((LdcInsnNode) insn).cst)) {
                        AbstractInsnNode next = insn.getNext();
                        if (next instanceof IntInsnNode && next.getOpcode() == NEWARRAY
                            && ((IntInsnNode) next).operand == T_BYTE) {
                            mn.instructions.insertBefore(insn, new MethodInsnNode(
                                INVOKESTATIC, "rgds/render/RgdsWorldGen", "borrowMetaBuffer", "()[B", false));
                            mn.instructions.remove(insn);
                            mn.instructions.remove(next);
                            mod = true;
                            System.out.println("[RGDS Render] Reusing 64K Block/meta buffers in ChunkProviderGenerate");
                            break;
                        }
                    }
                }
            }
            if (RgdsProfiler.ENABLED) {
                if ("func_73154_d".equals(mn.name) && "(II)Lnet/minecraft/world/chunk/Chunk;".equals(mn.desc)) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.GEN_CHUNK);
                    mod = true;
                } else if ("func_147424_a".equals(mn.name) && "(II[Lnet/minecraft/block/Block;)V".equals(mn.desc)) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.GEN_NOISE);
                    mod = true;
                } else if ("func_147422_a".equals(mn.name) && "(II[Lnet/minecraft/block/Block;[B[Lnet/minecraft/world/biome/BiomeGenBase;)V".equals(mn.desc)) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.GEN_BIOME);
                    mod = true;
                } else if ("func_73153_a".equals(mn.name) && "(Lnet/minecraft/world/chunk/IChunkProvider;II)V".equals(mn.desc)) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.GEN_POP);
                    mod = true;
                }
            }
        }
        return mod ? write(cn) : bytes;
    }

    private static byte[] transformChunk(byte[] bytes) {
        final String CH = "net/minecraft/world/chunk/Chunk";
        ClassNode cn = read(bytes);
        if (!cn.interfaces.contains("rgds/render/IRgdsLightChunk")) {
            cn.interfaces.add("rgds/render/IRgdsLightChunk");
        }
        // rgdsStorageArrays()[Ljava/lang/Object;
        MethodNode m = new MethodNode(ACC_PUBLIC, "rgdsStorageArrays", "()[Ljava/lang/Object;", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new FieldInsnNode(GETFIELD, CH, "field_76652_q", "[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;"));
        m.instructions.add(new InsnNode(ARETURN));
        cn.methods.add(m);

        // rgdsHeightMap()[I
        m = new MethodNode(ACC_PUBLIC, "rgdsHeightMap", "()[I", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new FieldInsnNode(GETFIELD, CH, "field_76634_f", "[I"));
        m.instructions.add(new InsnNode(ARETURN));
        cn.methods.add(m);

        // rgdsSetModified()V
        m = new MethodNode(ACC_PUBLIC, "rgdsSetModified", "()V", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new InsnNode(ICONST_1));
        m.instructions.add(new FieldInsnNode(PUTFIELD, CH, "field_76643_l", "Z"));
        m.instructions.add(new InsnNode(RETURN));
        cn.methods.add(m);

        // rgdsIsEmptyChunk()Z
        m = new MethodNode(ACC_PUBLIC, "rgdsIsEmptyChunk", "()Z", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, CH, "func_76621_g", "()Z", false));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsGetSavedLight(Object, III)I
        m = new MethodNode(ACC_PUBLIC, "rgdsGetSavedLight", "(Ljava/lang/Object;III)I", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ALOAD, 1));
        m.instructions.add(new TypeInsnNode(CHECKCAST, "net/minecraft/world/EnumSkyBlock"));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new VarInsnNode(ILOAD, 3));
        m.instructions.add(new VarInsnNode(ILOAD, 4));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, CH, "func_76614_a", "(Lnet/minecraft/world/EnumSkyBlock;III)I", false));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsSetLight(Object, IIII)V
        m = new MethodNode(ACC_PUBLIC, "rgdsSetLight", "(Ljava/lang/Object;IIII)V", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ALOAD, 1));
        m.instructions.add(new TypeInsnNode(CHECKCAST, "net/minecraft/world/EnumSkyBlock"));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new VarInsnNode(ILOAD, 3));
        m.instructions.add(new VarInsnNode(ILOAD, 4));
        m.instructions.add(new VarInsnNode(ILOAD, 5));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, CH, "func_76633_a", "(Lnet/minecraft/world/EnumSkyBlock;IIII)V", false));
        m.instructions.add(new InsnNode(RETURN));
        cn.methods.add(m);

        // rgdsGetBlock(III)Object
        m = new MethodNode(ACC_PUBLIC, "rgdsGetBlock", "(III)Ljava/lang/Object;", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new VarInsnNode(ILOAD, 3));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, CH, "func_150810_a", "(III)Lnet/minecraft/block/Block;", false));
        m.instructions.add(new InsnNode(ARETURN));
        cn.methods.add(m);

        // rgdsGetOpacity(III)I
        m = new MethodNode(ACC_PUBLIC, "rgdsGetOpacity", "(III)I", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new VarInsnNode(ILOAD, 3));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, CH, "func_150808_b", "(III)I", false));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        if (RgdsProfiler.ENABLED) {
            for (Object mObj : cn.methods) {
                MethodNode mn = (MethodNode) mObj;
                if ("func_76603_b".equals(mn.name) && "()V".equals(mn.desc)) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.LIGHT_SKY);
                } else if (("func_76615_h".equals(mn.name) && "(III)V".equals(mn.desc))
                           || ("func_150809_p".equals(mn.name) && "()V".equals(mn.desc))) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.LIGHT_RELIGHT);
                } else if ("func_76607_a".equals(mn.name) && "([BIIZ)V".equals(mn.desc)) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.CLI_FILL);
                }
            }
        }
        return write(cn);
    }

    private static byte[] transformExtendedBlockStorage(byte[] bytes) {
        final String EBS = "net/minecraft/world/chunk/storage/ExtendedBlockStorage";
        final String NIB = "net/minecraft/world/chunk/NibbleArray";
        ClassNode cn = read(bytes);
        if (!cn.interfaces.contains("rgds/render/IRgdsLightStorage")) {
            cn.interfaces.add("rgds/render/IRgdsLightStorage");
        }
        // rgdsIsEmpty()Z
        MethodNode m = new MethodNode(ACC_PUBLIC, "rgdsIsEmpty", "()Z", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, EBS, "func_76663_a", "()Z", false));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsSkyNibble()[B (null-safe)
        m = new MethodNode(ACC_PUBLIC, "rgdsSkyNibble", "()[B", null, null);
        LabelNode skyNull = new LabelNode();
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new FieldInsnNode(GETFIELD, EBS, "field_76685_h", "L" + NIB + ";"));
        m.instructions.add(new InsnNode(DUP));
        m.instructions.add(new JumpInsnNode(IFNULL, skyNull));
        m.instructions.add(new FieldInsnNode(GETFIELD, NIB, "field_76585_a", "[B"));
        m.instructions.add(new InsnNode(ARETURN));
        m.instructions.add(skyNull);
        m.instructions.add(new InsnNode(POP));
        m.instructions.add(new InsnNode(ACONST_NULL));
        m.instructions.add(new InsnNode(ARETURN));
        cn.methods.add(m);

        // rgdsBlkNibble()[B (null-safe)
        m = new MethodNode(ACC_PUBLIC, "rgdsBlkNibble", "()[B", null, null);
        LabelNode blkNull = new LabelNode();
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new FieldInsnNode(GETFIELD, EBS, "field_76679_g", "L" + NIB + ";"));
        m.instructions.add(new InsnNode(DUP));
        m.instructions.add(new JumpInsnNode(IFNULL, blkNull));
        m.instructions.add(new FieldInsnNode(GETFIELD, NIB, "field_76585_a", "[B"));
        m.instructions.add(new InsnNode(ARETURN));
        m.instructions.add(blkNull);
        m.instructions.add(new InsnNode(POP));
        m.instructions.add(new InsnNode(ACONST_NULL));
        m.instructions.add(new InsnNode(ARETURN));
        cn.methods.add(m);

        // rgdsGetBlock(III)Object
        m = new MethodNode(ACC_PUBLIC, "rgdsGetBlock", "(III)Ljava/lang/Object;", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new VarInsnNode(ILOAD, 3));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, EBS, "func_150819_a", "(III)Lnet/minecraft/block/Block;", false));
        m.instructions.add(new InsnNode(ARETURN));
        cn.methods.add(m);

        return write(cn);
    }

    private static byte[] transformWorld(byte[] bytes) {
        final String W = "net/minecraft/world/World";
        ClassNode cn = read(bytes);
        if (!cn.interfaces.contains("rgds/render/IRgdsLightWorld")) {
            cn.interfaces.add("rgds/render/IRgdsLightWorld");
        }
        cn.methods.add(intFieldGetter("rgdsIsRemote", W, "field_72995_K", "Z"));

        // rgdsHasNoSky()Z
        MethodNode m = new MethodNode(ACC_PUBLIC, "rgdsHasNoSky", "()Z", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new FieldInsnNode(GETFIELD, W, "field_73011_w", "Lnet/minecraft/world/WorldProvider;"));
        m.instructions.add(new FieldInsnNode(GETFIELD, "net/minecraft/world/WorldProvider", "field_76576_e", "Z"));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsChunkExists(II)Z
        m = new MethodNode(ACC_PUBLIC, "rgdsChunkExists", "(II)Z", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, W, "func_72916_c", "(II)Z", false));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsGetChunk(II)Object
        m = new MethodNode(ACC_PUBLIC, "rgdsGetChunk", "(II)Ljava/lang/Object;", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, W, "func_72964_e", "(II)Lnet/minecraft/world/chunk/Chunk;", false));
        m.instructions.add(new InsnNode(ARETURN));
        cn.methods.add(m);

        // rgdsLightQueue()[I
        m = new MethodNode(ACC_PUBLIC, "rgdsLightQueue", "()[I", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new FieldInsnNode(GETFIELD, W, "field_72994_J", "[I"));
        m.instructions.add(new InsnNode(ARETURN));
        cn.methods.add(m);

        // rgdsMarkRangeRender(IIIIII)V
        m = new MethodNode(ACC_PUBLIC, "rgdsMarkRangeRender", "(IIIIII)V", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new VarInsnNode(ILOAD, 3));
        m.instructions.add(new VarInsnNode(ILOAD, 4));
        m.instructions.add(new VarInsnNode(ILOAD, 5));
        m.instructions.add(new VarInsnNode(ILOAD, 6));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, W, "func_147458_c", "(IIIIII)V", false));
        m.instructions.add(new InsnNode(RETURN));
        cn.methods.add(m);

        // rgdsBlockLightVal(Object, III)I -> Block.getLightValue(IBlockAccess, x, y, z)
        m = new MethodNode(ACC_PUBLIC, "rgdsBlockLightVal", "(Ljava/lang/Object;III)I", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 1));
        m.instructions.add(new TypeInsnNode(CHECKCAST, "net/minecraft/block/Block"));
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new VarInsnNode(ILOAD, 3));
        m.instructions.add(new VarInsnNode(ILOAD, 4));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, "net/minecraft/block/Block", "getLightValue",
                                              "(Lnet/minecraft/world/IBlockAccess;III)I", false));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsBlockLightOpacity(Object, III)I -> Block.getLightOpacity(IBlockAccess, x, y, z)
        m = new MethodNode(ACC_PUBLIC, "rgdsBlockLightOpacity", "(Ljava/lang/Object;III)I", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 1));
        m.instructions.add(new TypeInsnNode(CHECKCAST, "net/minecraft/block/Block"));
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new VarInsnNode(ILOAD, 3));
        m.instructions.add(new VarInsnNode(ILOAD, 4));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, "net/minecraft/block/Block", "getLightOpacity",
                                              "(Lnet/minecraft/world/IBlockAccess;III)I", false));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("func_147463_c".equals(mn.name) && "(Lnet/minecraft/world/EnumSkyBlock;III)Z".equals(mn.desc)) {
                if (RgdsLightEngine.ENABLED) {
                    int rSlot = allocateLongLocal(mn);
                    InsnList pre = new InsnList();
                    LabelNode fallback = new LabelNode();
                    pre.add(new VarInsnNode(ALOAD, 0));
                    pre.add(new VarInsnNode(ALOAD, 1));
                    pre.add(new VarInsnNode(ILOAD, 2));
                    pre.add(new VarInsnNode(ILOAD, 3));
                    pre.add(new VarInsnNode(ILOAD, 4));
                    pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsLightEngine", "updateLightByType",
                                               "(Ljava/lang/Object;Ljava/lang/Object;III)I", false));
                    pre.add(new InsnNode(DUP));
                    pre.add(new VarInsnNode(ISTORE, rSlot));
                    pre.add(new JumpInsnNode(IFLT, fallback));
                    pre.add(new VarInsnNode(ILOAD, rSlot));
                    pre.add(new InsnNode(IRETURN));
                    pre.add(fallback);
                    mn.instructions.insert(pre);
                    System.out.println("[RGDS Render] Hooked World.func_147463_c (4x4 cached fast light engine)");
                }
                if (RgdsProfiler.ENABLED) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.LIGHT_UPD);
                }
            }
        }
        return write(cn);
    }

    private static byte[] transformChunkProviderServer(byte[] bytes) {
        ClassNode cn = read(bytes);
        boolean mod = false;
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if (RgdsWorldGen.FAST_IO && "func_73156_b".equals(mn.name) && "()Z".equals(mn.desc)) {
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof IntInsnNode && insn.getOpcode() == BIPUSH
                        && ((IntInsnNode) insn).operand == 100) {
                        ((IntInsnNode) insn).operand = RgdsWorldGen.UNLOAD_PER_TICK;
                        mod = true;
                        System.out.println("[RGDS Render] Capped ChunkProviderServer unload batch from 100 to " + RgdsWorldGen.UNLOAD_PER_TICK + "/tick");
                        break;
                    }
                }
            }
            if (RgdsProfiler.ENABLED) {
                if ("func_73158_c".equals(mn.name) && "(II)Lnet/minecraft/world/chunk/Chunk;".equals(mn.desc)) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.SRV_LOAD);
                    mod = true;
                } else if ("func_73156_b".equals(mn.name) && "()Z".equals(mn.desc)) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.SRV_UNLOAD);
                    mod = true;
                }
            }
        }
        return mod ? write(cn) : bytes;
    }

    private static byte[] transformPlayerManager(byte[] bytes) {
        if (!RgdsServerChunkPacer.ENABLED) return bytes;
        ClassNode cn = read(bytes);
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("func_72683_a".equals(mn.name) && "(Lnet/minecraft/entity/player/EntityPlayerMP;)V".equals(mn.desc)) {
                InsnList pre = new InsnList();
                LabelNode van = new LabelNode();
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new VarInsnNode(ALOAD, 1));
                pre.add(new InsnNode(ICONST_1));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsServerChunkPacer", "handlePlayerMove",
                                           "(Ljava/lang/Object;Ljava/lang/Object;Z)Z", false));
                pre.add(new JumpInsnNode(IFEQ, van));
                pre.add(new InsnNode(RETURN));
                pre.add(van);
                mn.instructions.insert(pre);
            } else if ("func_72685_d".equals(mn.name) && "(Lnet/minecraft/entity/player/EntityPlayerMP;)V".equals(mn.desc)) {
                InsnList pre = new InsnList();
                LabelNode van = new LabelNode();
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new VarInsnNode(ALOAD, 1));
                pre.add(new InsnNode(ICONST_0));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsServerChunkPacer", "handlePlayerMove",
                                           "(Ljava/lang/Object;Ljava/lang/Object;Z)Z", false));
                pre.add(new JumpInsnNode(IFEQ, van));
                pre.add(new InsnNode(RETURN));
                pre.add(van);
                mn.instructions.insert(pre);
            } else if ("func_72695_c".equals(mn.name) && "(Lnet/minecraft/entity/player/EntityPlayerMP;)V".equals(mn.desc)) {
                InsnList pre = new InsnList();
                pre.add(new VarInsnNode(ALOAD, 1));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsServerChunkPacer", "onPlayerRemoved",
                                           "(Ljava/lang/Object;)V", false));
                mn.instructions.insert(pre);
            } else if ("func_72693_b".equals(mn.name) && "()V".equals(mn.desc)) {
                InsnList pre = new InsnList();
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsServerChunkPacer", "onServerManagerTick",
                                           "(Ljava/lang/Object;)V", false));
                mn.instructions.insert(pre);
            }
        }
        System.out.println("[RGDS Render] Hooked PlayerManager (velocity-predictive chunk pacer + async prefetch)");
        return write(cn);
    }

    private static byte[] transformS21Packet(byte[] bytes) {
        ClassNode cn = read(bytes);
        boolean mod = false;
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("<init>".equals(mn.name) && "(Lnet/minecraft/world/chunk/Chunk;ZI)V".equals(mn.desc)) {
                if (RgdsWorldGen.LAZY_PACKET_COMPRESS) {
                    // Truncate right after `putfield field_149278_f` (uncompressed data), skipping Deflater!
                    AbstractInsnNode cutAfter = null;
                    for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                        if (insn instanceof FieldInsnNode && insn.getOpcode() == PUTFIELD
                            && "field_149278_f".equals(((FieldInsnNode) insn).name)) {
                            cutAfter = insn;
                            break;
                        }
                    }
                    if (cutAfter != null) {
                        AbstractInsnNode cur = cutAfter.getNext();
                        while (cur != null) {
                            AbstractInsnNode nxt = cur.getNext();
                            mn.instructions.remove(cur);
                            cur = nxt;
                        }
                        mn.instructions.add(new InsnNode(RETURN));
                        mn.tryCatchBlocks.clear();
                        if (mn.localVariables != null) mn.localVariables.clear();
                        mod = true;
                        System.out.println("[RGDS Render] Deferred S21PacketChunkData Deflater to network write");
                    }
                }
                if (RgdsProfiler.ENABLED) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.PKT_BULK);
                    mod = true;
                }
            } else if (RgdsWorldGen.LAZY_PACKET_COMPRESS && "func_148840_b".equals(mn.name)
                       && "(Lnet/minecraft/network/PacketBuffer;)V".equals(mn.desc)) {
                InsnList pre = new InsnList();
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsWorldGen", "ensureS21Compressed",
                                           "(Ljava/lang/Object;)V", false));
                mn.instructions.insert(pre);
                mod = true;
            }
        }
        return mod ? write(cn) : bytes;
    }

    private static byte[] transformS26Packet(byte[] bytes) {
        ClassNode cn = read(bytes);
        boolean mod = false;
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("<init>".equals(mn.name) && "(Ljava/util/List;)V".equals(mn.desc)) {
                if (RgdsWorldGen.LAZY_PACKET_COMPRESS) {
                    // Truncate right before `new java/util/zip/Deflater`, skipping Deflater in singleplayer!
                    AbstractInsnNode cutAt = null;
                    for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                        if (insn instanceof TypeInsnNode && insn.getOpcode() == NEW
                            && "java/util/zip/Deflater".equals(((TypeInsnNode) insn).desc)) {
                            cutAt = insn;
                            break;
                        }
                    }
                    if (cutAt != null) {
                        mn.instructions.insertBefore(cutAt, new InsnNode(RETURN));
                        AbstractInsnNode cur = cutAt;
                        while (cur != null) {
                            AbstractInsnNode nxt = cur.getNext();
                            mn.instructions.remove(cur);
                            cur = nxt;
                        }
                        mn.tryCatchBlocks.clear();
                        if (mn.localVariables != null) mn.localVariables.clear();
                        mod = true;
                        System.out.println("[RGDS Render] Deferred S26PacketMapChunkBulk Deflater to network write");
                    }
                }
                if (RgdsProfiler.ENABLED) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.PKT_BULK);
                    mod = true;
                }
            } else if (RgdsWorldGen.LAZY_PACKET_COMPRESS && "func_148840_b".equals(mn.name)
                       && "(Lnet/minecraft/network/PacketBuffer;)V".equals(mn.desc)) {
                InsnList pre = new InsnList();
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsWorldGen", "ensureS26Compressed",
                                           "(Ljava/lang/Object;)V", false));
                mn.instructions.insert(pre);
                mod = true;
            }
        }
        return mod ? write(cn) : bytes;
    }

    private static byte[] transformBlock(byte[] bytes) {
        final String BLK = "net/minecraft/block/Block";
        ClassNode cn = read(bytes);
        if (!cn.interfaces.contains("rgds/render/IRgdsBlock")) {
            cn.interfaces.add("rgds/render/IRgdsBlock");
        }
        // rgdsIsAir()Z -> this.func_149688_o() == Material.field_151579_a
        MethodNode m = new MethodNode(ACC_PUBLIC, "rgdsIsAir", "()Z", null, null);
        LabelNode notAir = new LabelNode();
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, BLK, "func_149688_o", "()Lnet/minecraft/block/material/Material;", false));
        m.instructions.add(new FieldInsnNode(GETSTATIC, "net/minecraft/block/material/Material", "field_151579_a", "Lnet/minecraft/block/material/Material;"));
        m.instructions.add(new JumpInsnNode(IF_ACMPNE, notAir));
        m.instructions.add(new InsnNode(ICONST_1));
        m.instructions.add(new InsnNode(IRETURN));
        m.instructions.add(notAir);
        m.instructions.add(new InsnNode(ICONST_0));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsHasTileEntity(I)Z
        m = new MethodNode(ACC_PUBLIC, "rgdsHasTileEntity", "(I)Z", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, BLK, "hasTileEntity", "(I)Z", false));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsRenderPass()I
        m = new MethodNode(ACC_PUBLIC, "rgdsRenderPass", "()I", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, BLK, "func_149701_w", "()I", false));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsCanRenderInPass(I)Z
        m = new MethodNode(ACC_PUBLIC, "rgdsCanRenderInPass", "(I)Z", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, BLK, "canRenderInPass", "(I)Z", false));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsRenderType()I
        m = new MethodNode(ACC_PUBLIC, "rgdsRenderType", "()I", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, BLK, "func_149645_b", "()I", false));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        return write(cn);
    }

    private static byte[] transformRenderBlocks(byte[] bytes) {
        final String RB = "net/minecraft/client/renderer/RenderBlocks";
        ClassNode cn = read(bytes);
        if (!cn.interfaces.contains("rgds/render/IRgdsRenderBlocks")) {
            cn.interfaces.add("rgds/render/IRgdsRenderBlocks");
        }
        // rgdsRenderBlock(Object, III)Z
        MethodNode m = new MethodNode(ACC_PUBLIC, "rgdsRenderBlock", "(Ljava/lang/Object;III)Z", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ALOAD, 1));
        m.instructions.add(new TypeInsnNode(CHECKCAST, "net/minecraft/block/Block"));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new VarInsnNode(ILOAD, 3));
        m.instructions.add(new VarInsnNode(ILOAD, 4));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, RB, "func_147805_b", "(Lnet/minecraft/block/Block;III)Z", false));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsSetAllFaces(Z)V
        m = new MethodNode(ACC_PUBLIC, "rgdsSetAllFaces", "(Z)V", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, RB, "func_147786_a", "(Z)V", false));
        m.instructions.add(new InsnNode(RETURN));
        cn.methods.add(m);

        // rgdsSetFlipTexture(Z)V
        m = new MethodNode(ACC_PUBLIC, "rgdsSetFlipTexture", "(Z)V", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, RB, "func_147753_b", "(Z)V", false));
        m.instructions.add(new InsnNode(RETURN));
        cn.methods.add(m);

        return write(cn);
    }

    private static byte[] transformChunkCache(byte[] bytes) {
        final String CC = "net/minecraft/world/ChunkCache";
        ClassNode cn = read(bytes);
        if (!cn.interfaces.contains("rgds/render/IRgdsChunkCache")) {
            cn.interfaces.add("rgds/render/IRgdsChunkCache");
        }
        // rgdsIsExtendedEmpty()Z
        MethodNode m = new MethodNode(ACC_PUBLIC, "rgdsIsExtendedEmpty", "()Z", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, CC, "func_72806_N", "()Z", false));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsGetMeta(III)I
        m = new MethodNode(ACC_PUBLIC, "rgdsGetMeta", "(III)I", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new VarInsnNode(ILOAD, 3));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, CC, "func_72805_g", "(III)I", false));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsGetTileEntity(III)Object
        m = new MethodNode(ACC_PUBLIC, "rgdsGetTileEntity", "(III)Ljava/lang/Object;", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new VarInsnNode(ILOAD, 3));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, CC, "func_147438_o", "(III)Lnet/minecraft/tileentity/TileEntity;", false));
        m.instructions.add(new InsnNode(ARETURN));
        cn.methods.add(m);

        return write(cn);
    }

    private static byte[] wrapMethods(byte[] bytes, String name, String desc, int profId) {
        ClassNode cn = read(bytes);
        boolean mod = false;
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if (name.equals(mn.name) && desc.equals(mn.desc)) {
                wrapMethodTiming(mn, profId);
                mod = true;
            }
        }
        return mod ? write(cn) : null;
    }

    private static int allocateLongLocal(MethodNode mn) {
        int max = (Type.getArgumentsAndReturnSizes(mn.desc) >> 2);
        if ((mn.access & ACC_STATIC) == 0) max = Math.max(max, 1);
        max = Math.max(max, mn.maxLocals);
        for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn instanceof VarInsnNode) {
                VarInsnNode v = (VarInsnNode) insn;
                int sz = (v.getOpcode() == LLOAD || v.getOpcode() == DLOAD || v.getOpcode() == LSTORE || v.getOpcode() == DSTORE) ? 2 : 1;
                if (v.var + sz > max) max = v.var + sz;
            } else if (insn instanceof IincInsnNode) {
                int v = ((IincInsnNode) insn).var + 1;
                if (v > max) max = v;
            }
        }
        mn.maxLocals = max + 2;
        return max;
    }

    private static void wrapMethodTiming(MethodNode mn, int profId) {
        int slot = allocateLongLocal(mn);
        InsnList enter = new InsnList();
        enter.add(new IntInsnNode(BIPUSH, profId));
        enter.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsChunkProfiler", "enter", "(I)J", false));
        enter.add(new VarInsnNode(LSTORE, slot));
        mn.instructions.insert(enter);

        for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            int op = insn.getOpcode();
            if (op == RETURN || op == IRETURN || op == LRETURN || op == FRETURN || op == DRETURN || op == ARETURN) {
                InsnList exit = new InsnList();
                exit.add(new IntInsnNode(BIPUSH, profId));
                exit.add(new VarInsnNode(LLOAD, slot));
                exit.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsChunkProfiler", "exit", "(IJ)V", false));
                mn.instructions.insertBefore(insn, exit);
            }
        }
    }

    private static void wrapCallTiming(MethodNode mn, AbstractInsnNode callInsn, int slot, int profId) {
        InsnList pre = new InsnList();
        pre.add(new IntInsnNode(BIPUSH, profId));
        pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsChunkProfiler", "enter", "(I)J", false));
        pre.add(new VarInsnNode(LSTORE, slot));
        mn.instructions.insertBefore(callInsn, pre);

        InsnList post = new InsnList();
        post.add(new IntInsnNode(BIPUSH, profId));
        post.add(new VarInsnNode(LLOAD, slot));
        post.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsChunkProfiler", "exit", "(IJ)V", false));
        mn.instructions.insert(callInsn, post);
    }

    private static byte[] transformSplash(byte[] bytes) {
        if (!SPLASH_FIX) return bytes;
        ClassNode cn = read(bytes);
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("<clinit>".equals(mn.name)) {
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof LdcInsnNode && Integer.valueOf(4194304).equals(((LdcInsnNode) insn).cst)) {
                        AbstractInsnNode next = insn.getNext();
                        if (next instanceof MethodInsnNode
                            && "org/lwjgl/BufferUtils".equals(((MethodInsnNode) next).owner)
                            && "createIntBuffer".equals(((MethodInsnNode) next).name)) {
                            ((LdcInsnNode) insn).cst = Integer.valueOf(1);
                            System.out.println("[RGDS Render] Reduced SplashProgress direct buffer from 16MB to 4B");
                            break;
                        }
                    }
                }
            }
        }
        return write(cn);
    }

    private static byte[] transformMinecraft(byte[] bytes) {
        ClassNode cn = read(bytes);
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("func_71411_J".equals(mn.name) && "()V".equals(mn.desc)) {
                if (ChunkVboManager.DIRECT_SWAP) {
                    InsnList pre = new InsnList();
                    pre.add(new VarInsnNode(ALOAD, 0));
                    pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/ChunkVboManager",
                                               "beginFrameMc", "(Ljava/lang/Object;)V", false));
                    mn.instructions.insert(pre);
                }
                Iterator<AbstractInsnNode> it = mn.instructions.iterator();
                while (it.hasNext()) {
                    AbstractInsnNode insn = it.next();
                    if (insn instanceof MethodInsnNode) {
                        MethodInsnNode m = (MethodInsnNode) insn;
                        if (NO_FLUSH && insn.getOpcode() == INVOKESTATIC
                            && "org/lwjgl/opengl/GL11".equals(m.owner)
                            && "glFlush".equals(m.name) && "()V".equals(m.desc)) {
                            it.remove();
                            System.out.println("[RGDS Render] Removed per-frame GL11.glFlush() in Minecraft.func_71411_J");
                        } else if (ChunkVboManager.DIRECT_SWAP
                                   && "net/minecraft/client/shader/Framebuffer".equals(m.owner)) {
                            if ("func_147610_a".equals(m.name) && "(Z)V".equals(m.desc)) {
                                m.setOpcode(INVOKESTATIC);
                                m.owner = "rgds/render/ChunkVboManager";
                                m.name = "bindMcFbo";
                                m.desc = "(Ljava/lang/Object;Z)V";
                            } else if ("func_147609_e".equals(m.name) && "()V".equals(m.desc)) {
                                m.setOpcode(INVOKESTATIC);
                                m.owner = "rgds/render/ChunkVboManager";
                                m.name = "unbindMcFbo";
                                m.desc = "(Ljava/lang/Object;)V";
                            } else if ("func_147615_c".equals(m.name) && "(II)V".equals(m.desc)) {
                                m.setOpcode(INVOKESTATIC);
                                m.owner = "rgds/render/ChunkVboManager";
                                m.name = "renderMcFbo";
                                m.desc = "(Ljava/lang/Object;II)V";
                            }
                        } else if ("net/minecraft/client/Minecraft".equals(m.owner)
                                   && "func_147120_f".equals(m.name) && "()V".equals(m.desc)) {
                            mn.instructions.insertBefore(insn, new MethodInsnNode(
                                INVOKESTATIC, "rgds/render/ChunkVboManager", "beforeSwap", "()V", false));
                            if (RgdsProfiler.ENABLED) {
                                mn.instructions.insertBefore(insn, new MethodInsnNode(
                                    INVOKESTATIC, "rgds/render/RgdsProfiler", "beginSwap", "()V", false));
                                mn.instructions.insert(insn, new MethodInsnNode(
                                    INVOKESTATIC, "rgds/render/RgdsProfiler", "endSwap", "()V", false));
                            }
                        } else if (RgdsProfiler.ENABLED
                                   && "net/minecraft/client/Minecraft".equals(m.owner)
                                   && "func_71407_l".equals(m.name) && "()V".equals(m.desc)) {
                            mn.instructions.insertBefore(insn, new MethodInsnNode(
                                INVOKESTATIC, "rgds/render/RgdsProfiler", "beginTick", "()V", false));
                            mn.instructions.insert(insn, new MethodInsnNode(
                                INVOKESTATIC, "rgds/render/RgdsProfiler", "endTick", "()V", false));
                        }
                    }
                }
            } else if ("func_71407_l".equals(mn.name) && "()V".equals(mn.desc)) {
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof MethodInsnNode) {
                        MethodInsnNode m = (MethodInsnNode) insn;
                        if (RgdsTickOptimizer.ANIM_TICK_DIV > 1
                            && "net/minecraft/client/renderer/texture/TextureManager".equals(m.owner)
                            && "func_110550_d".equals(m.name) && "()V".equals(m.desc)) {
                            m.setOpcode(INVOKESTATIC);
                            m.owner = "rgds/render/RgdsTickOptimizer";
                            m.name = "tickTextures";
                            m.desc = "(Ljava/lang/Object;)V";
                        } else if (RgdsTickOptimizer.SKIP_VOID_PARTICLES
                                   && "net/minecraft/client/multiplayer/WorldClient".equals(m.owner)
                                   && "func_73029_E".equals(m.name) && "(III)V".equals(m.desc)) {
                            m.setOpcode(INVOKESTATIC);
                            m.owner = "rgds/render/RgdsTickOptimizer";
                            m.name = "doVoidFogParticles";
                            m.desc = "(Ljava/lang/Object;III)V";
                        }
                    }
                }
            }
        }
        return write(cn);
    }

    private static byte[] transformEntityRenderer(byte[] bytes) {
        ClassNode cn = read(bytes);
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("func_78468_a".equals(mn.name) && "(IF)V".equals(mn.desc)) {
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn.getOpcode() == INVOKESTATIC && insn instanceof MethodInsnNode) {
                        MethodInsnNode m = (MethodInsnNode) insn;
                        if ("org/lwjgl/opengl/GL11".equals(m.owner)
                            && ("glFogi".equals(m.name) || "glFogf".equals(m.name))) {
                            m.owner = "rgds/render/GlStateCache";
                        }
                    }
                }
            } else if ("func_78480_b".equals(mn.name) && "(F)V".equals(mn.desc)) {
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof MethodInsnNode) {
                        MethodInsnNode m = (MethodInsnNode) insn;
                        if (ChunkVboManager.DIRECT_SWAP
                            && "net/minecraft/client/shader/Framebuffer".equals(m.owner)
                            && "func_147610_a".equals(m.name) && "(Z)V".equals(m.desc)) {
                            m.setOpcode(INVOKESTATIC);
                            m.owner = "rgds/render/ChunkVboManager";
                            m.name = "bindMcFbo";
                            m.desc = "(Ljava/lang/Object;Z)V";
                        } else if (RgdsProfiler.ENABLED
                                   && "net/minecraft/client/gui/GuiIngame".equals(m.owner)
                                   && "func_73830_a".equals(m.name)) {
                            mn.instructions.insertBefore(insn, new MethodInsnNode(
                                INVOKESTATIC, "rgds/render/RgdsProfiler", "beginHud", "()V", false));
                            AbstractInsnNode after = new MethodInsnNode(
                                INVOKESTATIC, "rgds/render/RgdsProfiler", "endHud", "()V", false);
                            mn.instructions.insert(insn, after);
                            insn = after;
                        }
                    }
                }
            } else if (RgdsProfiler.ENABLED && "func_78471_a".equals(mn.name) && "(FJ)V".equals(mn.desc)) {
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof MethodInsnNode) {
                        MethodInsnNode m = (MethodInsnNode) insn;
                        String prof = null;
                        if (("net/minecraft/client/renderer/RenderGlobal".equals(m.owner) && "func_72716_a".equals(m.name))
                            || ("fastcraft/HC".equals(m.owner) && "t".equals(m.name))) {
                            prof = "ChunkUpd";
                        } else if ("net/minecraft/client/renderer/RenderGlobal".equals(m.owner)
                                   && "func_147589_a".equals(m.name)) {
                            prof = "Entities";
                        } else if ("net/minecraft/client/particle/EffectRenderer".equals(m.owner)
                                   && ("func_78872_b".equals(m.name) || "func_78874_a".equals(m.name))) {
                            prof = "Particles";
                        }
                        if (prof != null) {
                            mn.instructions.insertBefore(insn, new MethodInsnNode(
                                INVOKESTATIC, "rgds/render/RgdsProfiler", "begin" + prof, "()V", false));
                            AbstractInsnNode after = new MethodInsnNode(
                                INVOKESTATIC, "rgds/render/RgdsProfiler", "end" + prof, "()V", false);
                            mn.instructions.insert(insn, after);
                            insn = after;
                        }
                    }
                }
            } else if (RgdsTickOptimizer.LIGHTMAP_DIV > 1
                       && "func_78472_g".equals(mn.name) && "(F)V".equals(mn.desc)) {
                InsnList pre = new InsnList();
                LabelNode keep = new LabelNode();
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsTickOptimizer",
                                           "shouldUpdateLightmap", "()Z", false));
                pre.add(new JumpInsnNode(IFNE, keep));
                pre.add(new InsnNode(RETURN));
                pre.add(keep);
                mn.instructions.insert(pre);
            }
        }
        return write(cn);
    }

    private static byte[] transformEffectRenderer(byte[] bytes) {
        ClassNode cn = read(bytes);
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("func_78873_a".equals(mn.name) && "(Lnet/minecraft/client/particle/EntityFX;)V".equals(mn.desc)) {
                InsnList pre = new InsnList();
                LabelNode keep = new LabelNode();
                pre.add(new VarInsnNode(ALOAD, 1));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, "net/minecraft/client/particle/EffectRenderer",
                                          "field_78876_b", "[Ljava/util/List;"));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsCuller", "shouldAddParticle",
                                           "(Ljava/lang/Object;[Ljava/util/List;)Z", false));
                pre.add(new JumpInsnNode(IFNE, keep));
                pre.add(new InsnNode(RETURN));
                pre.add(keep);
                mn.instructions.insert(pre);
                System.out.println("[RGDS Render] Hooked EffectRenderer.func_78873_a");
            }
        }
        return write(cn);
    }

    private static byte[] transformTessellator(byte[] bytes) {
        ClassNode cn = read(bytes);
        for (Object fObj : cn.fields) {
            FieldNode fn = (FieldNode) fObj;
            fn.access = (fn.access & ~(ACC_PRIVATE | ACC_PROTECTED)) | ACC_PUBLIC;
        }
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("func_78379_d".equals(mn.name)) {
                mn.access = (mn.access & ~(ACC_PRIVATE | ACC_PROTECTED)) | ACC_PUBLIC;
            }
            if ("func_78381_a".equals(mn.name) && "()I".equals(mn.desc)) {
                InsnList pre = new InsnList();
                LabelNode vanilla = new LabelNode();
                LabelNode drawingOk = new LabelNode();
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/ChunkVboManager", "isCapturing", "()Z", false));
                pre.add(new JumpInsnNode(IFEQ, vanilla));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, "net/minecraft/client/renderer/Tessellator", "field_78415_z", "Z"));
                pre.add(new JumpInsnNode(IFNE, drawingOk));
                pre.add(new TypeInsnNode(NEW, "java/lang/IllegalStateException"));
                pre.add(new InsnNode(DUP));
                pre.add(new LdcInsnNode("Not tesselating!"));
                pre.add(new MethodInsnNode(INVOKESPECIAL, "java/lang/IllegalStateException", "<init>", "(Ljava/lang/String;)V", false));
                pre.add(new InsnNode(ATHROW));
                pre.add(drawingOk);
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new InsnNode(ICONST_0));
                pre.add(new FieldInsnNode(PUTFIELD, "net/minecraft/client/renderer/Tessellator", "field_78415_z", "Z"));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, "net/minecraft/client/renderer/Tessellator", "field_78405_h", "[I"));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, "net/minecraft/client/renderer/Tessellator", "field_78406_i", "I"));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, "net/minecraft/client/renderer/Tessellator", "field_78409_u", "I"));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, "net/minecraft/client/renderer/Tessellator", "field_78400_o", "Z"));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, "net/minecraft/client/renderer/Tessellator", "field_78414_p", "Z"));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, "net/minecraft/client/renderer/Tessellator", "field_78399_n", "Z"));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/ChunkVboManager", "appendVertices",
                                           "([IIIZZZ)I", false));
                pre.add(new VarInsnNode(ISTORE, 1));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new MethodInsnNode(INVOKEVIRTUAL, "net/minecraft/client/renderer/Tessellator", "func_78379_d", "()V", false));
                pre.add(new VarInsnNode(ILOAD, 1));
                pre.add(new InsnNode(IRETURN));
                pre.add(vanilla);
                mn.instructions.insert(pre);
                System.out.println("[RGDS Render] Hooked Tessellator.func_78381_a");
            }
        }
        return write(cn);
    }

    private static byte[] transformWorldRenderer(byte[] bytes) {
        final String WR = "net/minecraft/client/renderer/WorldRenderer";
        ClassNode cn = read(bytes);
        if (!cn.interfaces.contains("rgds/render/IRgdsChunk")) {
            cn.interfaces.add("rgds/render/IRgdsChunk");
        }
        cn.fields.add(new FieldNode(ACC_PUBLIC, "rgdsChunkId", "I", null, null));
        cn.fields.add(new FieldNode(ACC_PUBLIC, "rgdsVbo0", "I", null, null));
        cn.fields.add(new FieldNode(ACC_PUBLIC, "rgdsQuads0", "I", null, null));
        cn.fields.add(new FieldNode(ACC_PUBLIC, "rgdsVbo1", "I", null, null));
        cn.fields.add(new FieldNode(ACC_PUBLIC, "rgdsQuads1", "I", null, null));

        addWorldRendererInterfaceMethods(cn, WR);

        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("func_147890_b".equals(mn.name) && "(I)V".equals(mn.desc)) {
                InsnList pre = new InsnList();
                LabelNode vanilla = new LabelNode();
                pre.add(new FieldInsnNode(GETSTATIC, "rgds/render/ChunkVboManager", "VBO_ENABLED", "Z"));
                pre.add(new JumpInsnNode(IFEQ, vanilla));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/ChunkVboManager", "beginPass", "()V", false));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new VarInsnNode(ILOAD, 1));
                pre.add(new MethodInsnNode(INVOKESTATIC, "net/minecraftforge/client/ForgeHooksClient",
                                           "onPreRenderWorld", "(L" + WR + ";I)V", false));
                pre.add(new FieldInsnNode(GETSTATIC, "net/minecraft/client/renderer/Tessellator",
                                          "field_78398_a", "Lnet/minecraft/client/renderer/Tessellator;"));
                pre.add(new MethodInsnNode(INVOKEVIRTUAL, "net/minecraft/client/renderer/Tessellator",
                                           "func_78382_b", "()V", false));
                pre.add(new FieldInsnNode(GETSTATIC, "net/minecraft/client/renderer/Tessellator",
                                          "field_78398_a", "Lnet/minecraft/client/renderer/Tessellator;"));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, WR, "field_78923_c", "I"));
                pre.add(new InsnNode(INEG));
                pre.add(new InsnNode(I2D));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, WR, "field_78920_d", "I"));
                pre.add(new InsnNode(INEG));
                pre.add(new InsnNode(I2D));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new FieldInsnNode(GETFIELD, WR, "field_78921_e", "I"));
                pre.add(new InsnNode(INEG));
                pre.add(new InsnNode(I2D));
                pre.add(new MethodInsnNode(INVOKEVIRTUAL, "net/minecraft/client/renderer/Tessellator",
                                           "func_78373_b", "(DDD)V", false));
                pre.add(new InsnNode(RETURN));
                pre.add(vanilla);
                mn.instructions.insert(pre);
            } else if ("func_147891_a".equals(mn.name)
                       && "(ILnet/minecraft/entity/EntityLivingBase;)V".equals(mn.desc)) {
                int profSlot = RgdsProfiler.ENABLED ? allocateLongLocal(mn) : -1;
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof MethodInsnNode) {
                        MethodInsnNode m = (MethodInsnNode) insn;
                        if ("org/lwjgl/opengl/GL11".equals(m.owner)
                            && ("glPopMatrix".equals(m.name) || "glEndList".equals(m.name))) {
                            if (RgdsProfiler.ENABLED && !ChunkVboManager.VBO_ENABLED && "glEndList".equals(m.name)) {
                                wrapCallTiming(mn, insn, profSlot, RgdsChunkProfiler.MESH_GLLIST);
                            }
                            LabelNode skip = new LabelNode();
                            InsnList guard = new InsnList();
                            guard.add(new FieldInsnNode(GETSTATIC, "rgds/render/ChunkVboManager", "VBO_ENABLED", "Z"));
                            guard.add(new JumpInsnNode(IFNE, skip));
                            mn.instructions.insertBefore(insn, guard);
                            mn.instructions.insert(insn, skip);
                        } else if (RgdsProfiler.ENABLED
                                   && "net/minecraft/client/renderer/Tessellator".equals(m.owner)
                                   && "func_78381_a".equals(m.name)) {
                            wrapCallTiming(mn, insn, profSlot, RgdsChunkProfiler.MESH_TESS);
                        } else if ("net/minecraftforge/client/ForgeHooksClient".equals(m.owner)
                                   && "onPostRenderWorld".equals(m.name)) {
                            LabelNode skipEnd = new LabelNode();
                            InsnList post = new InsnList();
                            post.add(new FieldInsnNode(GETSTATIC, "rgds/render/ChunkVboManager", "VBO_ENABLED", "Z"));
                            post.add(new JumpInsnNode(IFEQ, skipEnd));
                            post.add(new VarInsnNode(ALOAD, 0));
                            post.add(new VarInsnNode(ILOAD, 1));
                            post.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/ChunkVboManager", "endPass",
                                                        "(Lrgds/render/IRgdsChunk;I)V", false));
                            post.add(skipEnd);
                            mn.instructions.insert(insn, post);
                        }
                    }
                }
            } else if ("func_147892_a".equals(mn.name)
                       && "(Lnet/minecraft/entity/EntityLivingBase;)V".equals(mn.desc)) {
                int profCallSlot = RgdsProfiler.ENABLED ? allocateLongLocal(mn) : -1;
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof MethodInsnNode) {
                        MethodInsnNode m = (MethodInsnNode) insn;
                        if (RgdsProfiler.ENABLED
                            && "net/minecraft/world/ChunkCache".equals(m.owner)
                            && "<init>".equals(m.name)) {
                            wrapCallTiming(mn, insn, profCallSlot, RgdsChunkProfiler.MESH_CACHE);
                        } else if (RgdsProfiler.ENABLED
                                   && "net/minecraft/client/renderer/Tessellator".equals(m.owner)
                                   && "func_78381_a".equals(m.name)) {
                            wrapCallTiming(mn, insn, profCallSlot, RgdsChunkProfiler.MESH_TESS);
                        } else if (ChunkVboManager.VBO_ENABLED
                            && "net/minecraft/client/renderer/RenderBlocks".equals(m.owner)
                            && "func_147805_b".equals(m.name)
                            && "(Lnet/minecraft/block/Block;III)Z".equals(m.desc)) {
                            AbstractInsnNode blockLoad = prevRealInsn(prevRealInsn(prevRealInsn(prevRealInsn(insn))));
                            if (blockLoad != null && blockLoad.getOpcode() == ALOAD) {
                                InsnList tag = new InsnList();
                                tag.add(new InsnNode(DUP));
                                tag.add(new MethodInsnNode(INVOKEVIRTUAL, "net/minecraft/block/Block",
                                                           "func_149662_c", "()Z", false));
                                tag.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/ChunkVboManager",
                                                           "onBlockOpaque", "(Z)V", false));
                                mn.instructions.insert(blockLoad, tag);
                            }
                        }
                    } else if (insn.getOpcode() == RETURN) {
                        LabelNode skipClear = new LabelNode();
                        InsnList post = new InsnList();
                        post.add(new FieldInsnNode(GETSTATIC, "rgds/render/ChunkVboManager", "VBO_ENABLED", "Z"));
                        post.add(new JumpInsnNode(IFEQ, skipClear));
                        post.add(new VarInsnNode(ALOAD, 0));
                        post.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/ChunkVboManager", "clearSkipped",
                                                    "(Lrgds/render/IRgdsChunk;)V", false));
                        post.add(skipClear);
                        mn.instructions.insertBefore(insn, post);
                    }
                }
                if (RgdsProfiler.ENABLED) {
                    wrapMethodTiming(mn, RgdsChunkProfiler.MESH_TOTAL);
                }
            } else if ("func_78910_b".equals(mn.name) && "()V".equals(mn.desc)) {
                LabelNode skipRel = new LabelNode();
                InsnList pre = new InsnList();
                pre.add(new FieldInsnNode(GETSTATIC, "rgds/render/ChunkVboManager", "VBO_ENABLED", "Z"));
                pre.add(new JumpInsnNode(IFEQ, skipRel));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/ChunkVboManager", "releaseChunk",
                                            "(Lrgds/render/IRgdsChunk;)V", false));
                pre.add(skipRel);
                mn.instructions.insert(pre);
            } else if ("func_78913_a".equals(mn.name) && "(III)V".equals(mn.desc)) {
                AbstractInsnNode newListAnchor = null;
                AbstractInsnNode endListAnchor = null;
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof MethodInsnNode) {
                        MethodInsnNode m = (MethodInsnNode) insn;
                        if ("org/lwjgl/opengl/GL11".equals(m.owner) && "glNewList".equals(m.name)) {
                            // Step back to ALOAD 0 before getfield field_78942_y
                            AbstractInsnNode cur = insn.getPrevious();
                            while (cur != null && !(cur.getOpcode() == ALOAD && ((VarInsnNode) cur).var == 0)) {
                                cur = cur.getPrevious();
                            }
                            newListAnchor = cur;
                        } else if ("org/lwjgl/opengl/GL11".equals(m.owner) && "glEndList".equals(m.name)) {
                            endListAnchor = insn;
                        }
                    }
                }
                if (newListAnchor != null && endListAnchor != null) {
                    LabelNode skipOcc = new LabelNode();
                    InsnList guard = new InsnList();
                    guard.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/ChunkVboManager",
                                                 "shouldSkipOcclusionList", "()Z", false));
                    guard.add(new JumpInsnNode(IFNE, skipOcc));
                    mn.instructions.insertBefore(newListAnchor, guard);
                    mn.instructions.insert(endListAnchor, skipOcc);
                }
            }
        }
        System.out.println("[RGDS Render] Transformed WorldRenderer for VBOs");
        return write(cn);
    }

    private static void addWorldRendererInterfaceMethods(ClassNode cn, String wr) {
        // rgdsGetChunkId()I
        MethodNode m = new MethodNode(ACC_PUBLIC, "rgdsGetChunkId", "()I", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new FieldInsnNode(GETFIELD, wr, "rgdsChunkId", "I"));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsSetChunkId(I)V
        m = new MethodNode(ACC_PUBLIC, "rgdsSetChunkId", "(I)V", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new FieldInsnNode(PUTFIELD, wr, "rgdsChunkId", "I"));
        m.instructions.add(new InsnNode(RETURN));
        cn.methods.add(m);

        // rgdsGetVbo(I)I
        m = new MethodNode(ACC_PUBLIC, "rgdsGetVbo", "(I)I", null, null);
        LabelNode p1 = new LabelNode();
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new JumpInsnNode(IFNE, p1));
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new FieldInsnNode(GETFIELD, wr, "rgdsVbo0", "I"));
        m.instructions.add(new InsnNode(IRETURN));
        m.instructions.add(p1);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new FieldInsnNode(GETFIELD, wr, "rgdsVbo1", "I"));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsGetQuads(I)I
        m = new MethodNode(ACC_PUBLIC, "rgdsGetQuads", "(I)I", null, null);
        p1 = new LabelNode();
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new JumpInsnNode(IFNE, p1));
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new FieldInsnNode(GETFIELD, wr, "rgdsQuads0", "I"));
        m.instructions.add(new InsnNode(IRETURN));
        m.instructions.add(p1);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new FieldInsnNode(GETFIELD, wr, "rgdsQuads1", "I"));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsSetPass(III)V
        m = new MethodNode(ACC_PUBLIC, "rgdsSetPass", "(III)V", null, null);
        p1 = new LabelNode();
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new JumpInsnNode(IFNE, p1));
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new FieldInsnNode(PUTFIELD, wr, "rgdsVbo0", "I"));
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 3));
        m.instructions.add(new FieldInsnNode(PUTFIELD, wr, "rgdsQuads0", "I"));
        m.instructions.add(new InsnNode(RETURN));
        m.instructions.add(p1);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 2));
        m.instructions.add(new FieldInsnNode(PUTFIELD, wr, "rgdsVbo1", "I"));
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 3));
        m.instructions.add(new FieldInsnNode(PUTFIELD, wr, "rgdsQuads1", "I"));
        m.instructions.add(new InsnNode(RETURN));
        cn.methods.add(m);

        cn.methods.add(intFieldGetter("rgdsPosX", wr, "field_78923_c", "I"));
        cn.methods.add(intFieldGetter("rgdsPosY", wr, "field_78920_d", "I"));
        cn.methods.add(intFieldGetter("rgdsPosZ", wr, "field_78921_e", "I"));
        cn.methods.add(intFieldGetter("rgdsPosXPlus", wr, "field_78925_n", "I"));
        cn.methods.add(intFieldGetter("rgdsPosZPlus", wr, "field_78940_p", "I"));
        cn.methods.add(intFieldGetter("rgdsInFrustum", wr, "field_78927_l", "Z"));
        cn.methods.add(intFieldGetter("rgdsNeedsUpdate", wr, "field_78939_q", "Z"));

        // rgdsSetInFrustum(Z)V
        m = new MethodNode(ACC_PUBLIC, "rgdsSetInFrustum", "(Z)V", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new FieldInsnNode(PUTFIELD, wr, "field_78927_l", "Z"));
        m.instructions.add(new InsnNode(RETURN));
        cn.methods.add(m);

        // rgdsSkipPass(I)Z
        m = new MethodNode(ACC_PUBLIC, "rgdsSkipPass", "(I)Z", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new FieldInsnNode(GETFIELD, wr, "field_78928_m", "[Z"));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new InsnNode(BALOAD));
        m.instructions.add(new InsnNode(IRETURN));
        cn.methods.add(m);

        // rgdsClearNeedsUpdate()V
        m = new MethodNode(ACC_PUBLIC, "rgdsClearNeedsUpdate", "()V", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new InsnNode(ICONST_0));
        m.instructions.add(new FieldInsnNode(PUTFIELD, wr, "field_78939_q", "Z"));
        m.instructions.add(new InsnNode(RETURN));
        cn.methods.add(m);

        // rgdsUpdateRenderer(Object)V
        m = new MethodNode(ACC_PUBLIC, "rgdsUpdateRenderer", "(Ljava/lang/Object;)V", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ALOAD, 1));
        m.instructions.add(new TypeInsnNode(CHECKCAST, "net/minecraft/entity/EntityLivingBase"));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, wr, "func_147892_a",
                                              "(Lnet/minecraft/entity/EntityLivingBase;)V", false));
        m.instructions.add(new InsnNode(RETURN));
        cn.methods.add(m);

        // rgdsDistSq(Object)F
        m = new MethodNode(ACC_PUBLIC, "rgdsDistSq", "(Ljava/lang/Object;)F", null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ALOAD, 1));
        m.instructions.add(new TypeInsnNode(CHECKCAST, "net/minecraft/entity/Entity"));
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, wr, "func_78912_a",
                                              "(Lnet/minecraft/entity/Entity;)F", false));
        m.instructions.add(new InsnNode(FRETURN));
        cn.methods.add(m);
    }

    private static MethodNode intFieldGetter(String methodName, String owner, String field, String desc) {
        MethodNode m = new MethodNode(ACC_PUBLIC, methodName, "()" + desc, null, null);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new FieldInsnNode(GETFIELD, owner, field, desc));
        m.instructions.add(new InsnNode(IRETURN));
        return m;
    }

    private static byte[] transformRenderGlobal(byte[] bytes) {
        ClassNode cn = read(bytes);
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("func_72724_a".equals(mn.name) && "(IIID)I".equals(mn.desc)) {
                InsnList pre = new InsnList();
                LabelNode vanilla = new LabelNode();
                pre.add(new FieldInsnNode(GETSTATIC, "rgds/render/ChunkVboManager", "VBO_ENABLED", "Z"));
                pre.add(new JumpInsnNode(IFEQ, vanilla));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new VarInsnNode(ILOAD, 1));
                pre.add(new VarInsnNode(ILOAD, 2));
                pre.add(new VarInsnNode(ILOAD, 3));
                pre.add(new VarInsnNode(DLOAD, 4));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/ChunkVboManager", "renderSorted",
                                           "(Ljava/lang/Object;IIID)I", false));
                pre.add(new InsnNode(IRETURN));
                pre.add(vanilla);
                mn.instructions.insert(pre);
                System.out.println("[RGDS Render] Hooked RenderGlobal.func_72724_a");
            } else if ("func_72716_a".equals(mn.name)
                       && "(Lnet/minecraft/entity/EntityLivingBase;Z)Z".equals(mn.desc)) {
                InsnList pre = new InsnList();
                LabelNode vanilla = new LabelNode();
                pre.add(new FieldInsnNode(GETSTATIC, "rgds/render/RgdsChunkScheduler", "ENABLED", "Z"));
                pre.add(new JumpInsnNode(IFEQ, vanilla));
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new VarInsnNode(ALOAD, 1));
                pre.add(new VarInsnNode(ILOAD, 2));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsChunkScheduler", "updateRenderers",
                                           "(Ljava/lang/Object;Ljava/lang/Object;Z)Z", false));
                pre.add(new InsnNode(IRETURN));
                pre.add(vanilla);
                mn.instructions.insert(pre);
                System.out.println("[RGDS Render] Hooked RenderGlobal.func_72716_a");
            } else if ("func_147589_a".equals(mn.name)
                       && "(Lnet/minecraft/entity/EntityLivingBase;Lnet/minecraft/client/renderer/culling/ICamera;F)V".equals(mn.desc)) {
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof MethodInsnNode) {
                        MethodInsnNode m = (MethodInsnNode) insn;
                        if ("net/minecraft/client/renderer/entity/RenderManager".equals(m.owner)
                            && "func_147937_a".equals(m.name)) {
                            m.setOpcode(INVOKESTATIC);
                            m.owner = "rgds/render/RgdsCuller";
                            m.name = "renderEntityIfInRange";
                            m.desc = "(Ljava/lang/Object;Ljava/lang/Object;F)Z";
                        } else if ("net/minecraft/client/renderer/tileentity/TileEntityRendererDispatcher".equals(m.owner)
                                   && "func_147544_a".equals(m.name)) {
                            m.setOpcode(INVOKESTATIC);
                            m.owner = "rgds/render/RgdsCuller";
                            m.name = "renderTileEntityIfInRange";
                            m.desc = "(Ljava/lang/Object;Ljava/lang/Object;F)V";
                        }
                    }
                }
                System.out.println("[RGDS Render] Hooked RenderGlobal.func_147589_a");
            } else if (ChunkVboManager.FOG_CULL && "func_72729_a".equals(mn.name)
                       && "(Lnet/minecraft/client/renderer/culling/ICamera;F)V".equals(mn.desc)) {
                InsnList pre = new InsnList();
                LabelNode vanilla = new LabelNode();
                pre.add(new VarInsnNode(ALOAD, 0));
                pre.add(new VarInsnNode(ALOAD, 1));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/ChunkVboManager", "clipRenderersNeon",
                                           "(Ljava/lang/Object;Ljava/lang/Object;)Z", false));
                pre.add(new JumpInsnNode(IFEQ, vanilla));
                pre.add(new InsnNode(RETURN));
                pre.add(vanilla);
                mn.instructions.insert(pre);
                System.out.println("[RGDS Render] Hooked RenderGlobal.func_72729_a (NEON frustum+fog cull)");
            } else if ("func_72719_a".equals(mn.name) && RgdsProfiler.ENABLED
                       && "(Lnet/minecraft/entity/EntityLivingBase;ID)I".equals(mn.desc)) {
                InsnList pre = new InsnList();
                pre.add(new VarInsnNode(ILOAD, 2));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsProfiler", "beginChunkPass", "(I)V", false));
                mn.instructions.insert(pre);
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn.getOpcode() == IRETURN) {
                        mn.instructions.insertBefore(insn, new MethodInsnNode(
                            INVOKESTATIC, "rgds/render/RgdsProfiler", "endChunkPass", "()V", false));
                    }
                }
            }
        }
        return write(cn);
    }

    private static byte[] transformRenderManager(byte[] bytes) {
        if (RgdsCuller.ENTITY_DIST_SQ <= 0.0) return bytes;
        ClassNode cn = read(bytes);
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("func_147937_a".equals(mn.name) && "(Lnet/minecraft/entity/Entity;F)Z".equals(mn.desc)) {
                InsnList pre = new InsnList();
                LabelNode keep = new LabelNode();
                pre.add(new VarInsnNode(ALOAD, 1));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsCuller",
                                           "shouldRenderEntity", "(Ljava/lang/Object;)Z", false));
                pre.add(new JumpInsnNode(IFNE, keep));
                pre.add(new InsnNode(ICONST_1));
                pre.add(new InsnNode(IRETURN));
                pre.add(keep);
                mn.instructions.insert(pre);
                System.out.println("[RGDS Render] Hooked RenderManager.func_147937_a");
            }
        }
        return write(cn);
    }

    private static byte[] transformTileEntityDispatcher(byte[] bytes) {
        if (RgdsCuller.TE_DIST_SQ <= 0.0) return bytes;
        ClassNode cn = read(bytes);
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("func_147544_a".equals(mn.name)
                && "(Lnet/minecraft/tileentity/TileEntity;F)V".equals(mn.desc)) {
                InsnList pre = new InsnList();
                LabelNode keep = new LabelNode();
                pre.add(new VarInsnNode(ALOAD, 1));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsCuller",
                                           "shouldRenderTileEntity", "(Ljava/lang/Object;)Z", false));
                pre.add(new JumpInsnNode(IFNE, keep));
                pre.add(new InsnNode(RETURN));
                pre.add(keep);
                mn.instructions.insert(pre);
                System.out.println("[RGDS Render] Hooked TileEntityRendererDispatcher.func_147544_a");
            }
        }
        return write(cn);
    }

    private static byte[] transformEntityRender(byte[] bytes) {
        if (RgdsCuller.SHADOW_DIST_SQ <= 0.0) return bytes;
        ClassNode cn = read(bytes);
        for (Object mObj : cn.methods) {
            MethodNode mn = (MethodNode) mObj;
            if ("func_76975_c".equals(mn.name)
                && "(Lnet/minecraft/entity/Entity;DDDFF)V".equals(mn.desc)) {
                InsnList pre = new InsnList();
                LabelNode keep = new LabelNode();
                pre.add(new VarInsnNode(DLOAD, 2));
                pre.add(new VarInsnNode(DLOAD, 4));
                pre.add(new VarInsnNode(DLOAD, 6));
                pre.add(new MethodInsnNode(INVOKESTATIC, "rgds/render/RgdsCuller",
                                           "shouldRenderShadow", "(DDD)Z", false));
                pre.add(new JumpInsnNode(IFNE, keep));
                pre.add(new InsnNode(RETURN));
                pre.add(keep);
                mn.instructions.insert(pre);
                System.out.println("[RGDS Render] Hooked Render.func_76975_c (shadow distance cull)");
            }
        }
        return write(cn);
    }

    /**
     * When directSwap renders straight to FBO 0, ScreenShotHelper's FBO path reads the stale
     * unused framebufferMc texture via glGetTexImage. Force it to take the glReadPixels(FBO 0)
     * path by replacing OpenGlHelper.isFramebufferEnabled() with false.
     */
    private static byte[] transformScreenShotHelper(byte[] bytes) {
        if (!ChunkVboManager.DIRECT_SWAP) return bytes;
        ClassNode cn = read(bytes);
        int patched = 0;
        for (Object mo : cn.methods) {
            MethodNode m = (MethodNode) mo;
            for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; ) {
                AbstractInsnNode next = insn.getNext();
                if (insn.getOpcode() == Opcodes.INVOKESTATIC && insn instanceof MethodInsnNode) {
                    MethodInsnNode mi = (MethodInsnNode) insn;
                    if (("func_148822_b".equals(mi.name) || "isFramebufferEnabled".equals(mi.name))
                            && "()Z".equals(mi.desc)) {
                        m.instructions.set(mi, new InsnNode(Opcodes.ICONST_0));
                        patched++;
                    }
                }
                insn = next;
            }
        }
        if (patched > 0) {
            System.out.println("[RGDS Render] Patched ScreenShotHelper (" + patched + " FBO checks -> FBO 0 glReadPixels)");
            return write(cn);
        }
        return bytes;
    }

    private static AbstractInsnNode prevRealInsn(AbstractInsnNode node) {
        if (node == null) return null;
        AbstractInsnNode cur = node.getPrevious();
        while (cur != null && cur.getOpcode() < 0) {
            cur = cur.getPrevious();
        }
        return cur;
    }

    private static ClassNode read(byte[] bytes) {
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        return cn;
    }

    private static byte[] write(ClassNode cn) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(cw);
        return cw.toByteArray();
    }
}
