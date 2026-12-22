package aoc.net;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.Set;

/**
 * Repairs the game's unfinished multiplayer on both ends of a match: this package is compiled into
 * the loader (players) and into the server jar, and both agents register this transformer.
 *
 * <ul>
 *   <li>{@link MatchLanguage}: the game keys countries by their translated name, so a client in
 *       another language than the server recognises no country at all.</li>
 *   <li>{@link ActionGuard}: {@code GameServer} threw away every attack stronger than 1000 and every
 *       change of country made after pressing Ready.</li>
 *   <li>{@link ExtraActions}: four player actions were never registered for the network, so using
 *       one broke the connection.</li>
 * </ul>
 *
 * Every insertion leaves the operand stack as it was, so the stack map frames stay valid.
 * {@code -Daoc.netpatches=false} switches all of it off: the match test uses that to prove that it
 * notices these faults ({@code tools/test-multiplayer.sh --unpatched}).
 */
public final class NetPatches implements ClassFileTransformer {
    private static final String MP = "ru/ius/david/cgs/multiplayer/";
    private static final String PROTOCOL = MP + "NetworkProtocol", SERVER = MP + "GameServer",
            CLIENT_JOIN = MP + "GameClient$1", MANAGER = MP + "MultiplayerManager", CLIENT_EVENTS = MP + "MultiplayerManager$7",
            WAR = "ru/ius/david/cgs/WarManager", LANGUAGE = "ru/ius/david/cgs/game/LanguageManager",
            SETTINGS = "ru/ius/david/cgs/game/SettingsManager";
    private static final String LOBBY_STATE = "L" + PROTOCOL + "$LobbyState;", START_MESSAGE = "L" + PROTOCOL + "$GameStartMessage;";
    private static final Set<String> PATCHED = Set.of(PROTOCOL, SERVER, CLIENT_JOIN, MANAGER, CLIENT_EVENTS, WAR);
    private static final String MATCH_LANGUAGE = "aoc/net/MatchLanguage", GUARD = "aoc/net/ActionGuard", EXTRA = "aoc/net/ExtraActions";

    public static boolean enabled() { return !"false".equals(System.getProperty("aoc.netpatches")); }

    @Override
    public byte[] transform(ClassLoader l, String name, Class<?> c, ProtectionDomain d, byte[] bytes) {
        if (!PATCHED.contains(name) || !enabled()) return null;
        try {
            ClassReader reader = new ClassReader(bytes);
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            int[] hits = new int[1];
            reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
                @Override
                public MethodVisitor visitMethod(int acc, String m, String desc, String sig, String[] ex) {
                    MethodVisitor mv = super.visitMethod(acc, m, desc, sig, ex);
                    MethodVisitor patched = patch(name, m, desc, mv, hits);
                    return patched == null ? mv : patched;
                }
            }, 0);
            if (hits[0] == 0) System.err.println("[aoc.net] Nothing to patch in " + name + ": the game changed, multiplayer may misbehave");
            return writer.toByteArray();
        } catch (Throwable t) {
            System.err.println("[aoc.net] Could not patch " + name + ": " + t);
            return null;
        }
    }

    private static MethodVisitor patch(String cls, String m, String desc, MethodVisitor mv, int[] hits) {
        switch (cls) {
            case PROTOCOL:
                if (!m.equals("registerToKryo")) return null;
                return new MethodVisitor(Opcodes.ASM9, mv) {
                    @Override
                    public void visitInsn(int op) {
                        if (op == Opcodes.RETURN) {
                            hits[0]++;
                            super.visitVarInsn(Opcodes.ALOAD, 0);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, EXTRA, "register", "(Lcom/esotericsoftware/kryo/Kryo;)V", false);
                        }
                        super.visitInsn(op);
                    }
                };
            case CLIENT_JOIN:
                // The unused "graphics quality" of a join request also carries the player's language.
                return new Redirect(mv, hits) {
                    @Override
                    boolean redirect(int op, String owner, String mName, String mDesc) {
                        if (!owner.equals(SETTINGS) || !mName.equals("getGraphicsQuality")) return false;
                        call(MATCH_LANGUAGE, "joinQuality", "(L" + SETTINGS + ";)I");
                        return true;
                    }
                };
            case CLIENT_EVENTS:
                if (m.equals("onLobbyState") && desc.equals("(" + LOBBY_STATE + ")V")) return atStart(mv, hits, 1, MATCH_LANGUAGE, "onLobby", desc);
                if (m.equals("onGameStart") && desc.equals("(" + START_MESSAGE + ")V")) return atStart(mv, hits, 1, MATCH_LANGUAGE, "onStart", desc);
                return null;
            case MANAGER:
                return m.equals("connectAsClient") ? atStart(mv, hits, 0, MATCH_LANGUAGE, "onConnecting", "()V") : null;
            case WAR:
                if (!m.equals("loadCountryNames")) return null;
                return new Redirect(mv, hits) {
                    @Override
                    boolean redirect(int op, String owner, String mName, String mDesc) {
                        if (!owner.equals(LANGUAGE) || op != Opcodes.INVOKESTATIC) return false;
                        if (!mName.equals("getLangSuffix") && !mName.equals("has") && !mName.equals("get")) return false;
                        call(MATCH_LANGUAGE, mName, mDesc);
                        return true;
                    }
                };
            case SERVER:
                if (m.equals("update") && desc.equals("(F)V")) return atStart(mv, hits, 0, GUARD, "beforeUpdate", "()V");
                if (m.equals("handleMessage")) {
                    return new MethodVisitor(Opcodes.ASM9, mv) {
                        @Override
                        public void visitCode() {
                            super.visitCode();
                            hits[0]++;
                            super.visitVarInsn(Opcodes.ALOAD, 0);
                            super.visitVarInsn(Opcodes.ALOAD, 1);
                            super.visitVarInsn(Opcodes.ALOAD, 2);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, GUARD, "check",
                                    "(L" + SERVER + ";Lcom/esotericsoftware/kryonet/Connection;Ljava/lang/Object;)V", false);
                        }

                        @Override
                        public void visitLdcInsn(Object value) {
                            // The guard has already limited attack power to what the country can have.
                            super.visitLdcInsn(Float.valueOf(1000f).equals(value) ? Float.valueOf(Float.MAX_VALUE) : value);
                        }
                    };
                }
                if (m.equals("processTick")) {
                    return new MethodVisitor(Opcodes.ASM9, mv) {
                        @Override
                        public void visitFieldInsn(int op, String owner, String f, String fDesc) {
                            if (op == Opcodes.PUTFIELD && owner.equals(PROTOCOL + "$TickMessage") && f.equals("actions")) {
                                hits[0]++;
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, EXTRA, "forClients", "(Ljava/util/ArrayList;)Ljava/util/ArrayList;", false);
                            }
                            super.visitFieldInsn(op, owner, f, fDesc);
                        }
                    };
                }
                return null;
            default:
                return null;
        }
    }

    /** Calls a static method first, with the method's first argument when {@code argSlot} is not 0. */
    private static MethodVisitor atStart(MethodVisitor mv, int[] hits, int argSlot, String owner, String hook, String desc) {
        return new MethodVisitor(Opcodes.ASM9, mv) {
            @Override
            public void visitCode() {
                super.visitCode();
                hits[0]++;
                if (argSlot != 0) super.visitVarInsn(Opcodes.ALOAD, argSlot);
                super.visitMethodInsn(Opcodes.INVOKESTATIC, owner, hook, desc, false);
            }
        };
    }

    /** Replaces calls by static ones that take the same stack values. */
    private abstract static class Redirect extends MethodVisitor {
        private final int[] hits;

        Redirect(MethodVisitor mv, int[] hits) {
            super(Opcodes.ASM9, mv);
            this.hits = hits;
        }

        abstract boolean redirect(int op, String owner, String name, String desc);

        void call(String owner, String name, String desc) {
            hits[0]++;
            super.visitMethodInsn(Opcodes.INVOKESTATIC, owner, name, desc, false);
        }

        @Override
        public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) {
            if (!redirect(op, owner, name, desc)) super.visitMethodInsn(op, owner, name, desc, itf);
        }
    }
}
