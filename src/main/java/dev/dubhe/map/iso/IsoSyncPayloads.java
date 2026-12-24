package dev.dubhe.map.iso;

import dev.dubhe.map.AleeveAtlas;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/// 2.5D 地表壳层客户端间同步负载（独立可选协议 `iso-1`）。
///
/// 服务端仅做同队转发与参数校验，不加载区块也不落盘。
public final class IsoSyncPayloads {
    public static final String PROTOCOL_VERSION = "iso-1";
    public static final int MAX_DIGEST_ENTRIES = 512;
    /// 单片上限 28 KiB，预留协议头后仍远小于 Minecraft 32 KiB 客户端上行限制。
    public static final int MAX_PART_BYTES = 28 * 1024;
    public static final int MAX_PARTS = 16;

    private IsoSyncPayloads() {
    }

    public record DigestEntry(int chunkX, int chunkZ, long version) {
    }

    public record IsoDigestPayload(String dimensionId, List<DigestEntry> entries,
            int batchIndex, int batchCount, @Nullable UUID senderId)
            implements CustomPacketPayload {
        public static final Type<IsoDigestPayload> TYPE = new Type<>(AleeveAtlas.id("iso_chunk_digest"));

        public static final StreamCodec<FriendlyByteBuf, IsoDigestPayload> STREAM_CODEC = StreamCodec.of(
                (buf, payload) -> {
                    buf.writeUtf(payload.dimensionId, 256);
                    buf.writeVarInt(payload.batchIndex);
                    buf.writeVarInt(payload.batchCount);
                    buf.writeBoolean(payload.senderId != null);
                    if (payload.senderId != null) {
                        buf.writeUUID(payload.senderId);
                    }
                    buf.writeVarInt(payload.entries.size());
                    for (DigestEntry e : payload.entries) {
                        buf.writeInt(e.chunkX);
                        buf.writeInt(e.chunkZ);
                        buf.writeVarLong(e.version);
                    }
                },
                buf -> {
                    String dim = buf.readUtf(256);
                    int batchIndex = buf.readVarInt();
                    int batchCount = buf.readVarInt();
                    UUID sender = buf.readBoolean() ? buf.readUUID() : null;
                    if (batchCount < 1 || batchIndex < 0 || batchIndex >= batchCount) {
                        throw new DecoderException("Invalid iso digest batch " + batchIndex + "/" + batchCount);
                    }
                    int count = buf.readVarInt();
                    if (count < 0 || count > MAX_DIGEST_ENTRIES) {
                        throw new DecoderException("Invalid iso digest entry count: " + count);
                    }
                    List<DigestEntry> entries = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        entries.add(new DigestEntry(buf.readInt(), buf.readInt(), buf.readVarLong()));
                    }
                    return new IsoDigestPayload(dim, entries, batchIndex, batchCount, sender);
                });

        public static List<IsoDigestPayload> split(String dimensionId, List<DigestEntry> all,
                @Nullable UUID senderId) {
            if (all.isEmpty()) {
                return List.of(new IsoDigestPayload(dimensionId, List.of(), 0, 1, senderId));
            }
            int batchCount = (all.size() + MAX_DIGEST_ENTRIES - 1) / MAX_DIGEST_ENTRIES;
            List<IsoDigestPayload> out = new ArrayList<>(batchCount);
            for (int i = 0; i < batchCount; i++) {
                int from = i * MAX_DIGEST_ENTRIES;
                int to = Math.min(all.size(), from + MAX_DIGEST_ENTRIES);
                out.add(new IsoDigestPayload(dimensionId, List.copyOf(all.subList(from, to)),
                        i, batchCount, senderId));
            }
            return out;
        }

        @Override
        public Type<IsoDigestPayload> type() {
            return TYPE;
        }
    }

    public record IsoDeltaPayload(String dimensionId, int chunkX, int chunkZ, long version,
            int partIndex, int partCount, byte[] data, @Nullable UUID targetPlayer)
            implements CustomPacketPayload {
        public static final Type<IsoDeltaPayload> TYPE = new Type<>(AleeveAtlas.id("iso_chunk_delta"));

        public static final StreamCodec<FriendlyByteBuf, IsoDeltaPayload> STREAM_CODEC = StreamCodec.of(
                (buf, payload) -> {
                    buf.writeUtf(payload.dimensionId, 256);
                    buf.writeInt(payload.chunkX);
                    buf.writeInt(payload.chunkZ);
                    buf.writeVarLong(payload.version);
                    buf.writeVarInt(payload.partIndex);
                    buf.writeVarInt(payload.partCount);
                    buf.writeBoolean(payload.targetPlayer != null);
                    if (payload.targetPlayer != null) {
                        buf.writeUUID(payload.targetPlayer);
                    }
                    buf.writeByteArray(payload.data);
                },
                buf -> {
                    String dim = buf.readUtf(256);
                    int cx = buf.readInt();
                    int cz = buf.readInt();
                    long version = buf.readVarLong();
                    int partIndex = buf.readVarInt();
                    int partCount = buf.readVarInt();
                    UUID target = buf.readBoolean() ? buf.readUUID() : null;
                    if (partCount < 1 || partCount > MAX_PARTS || partIndex < 0 || partIndex >= partCount) {
                        throw new DecoderException("Invalid iso delta part " + partIndex + "/" + partCount);
                    }
                    byte[] data = buf.readByteArray(MAX_PART_BYTES);
                    return new IsoDeltaPayload(dim, cx, cz, version, partIndex, partCount, data, target);
                });

        /// 将单个压缩后的 3D 区块壳层按 28 KiB 上限切分为一片或多片。
        public static List<IsoDeltaPayload> split(String dimensionId, int chunkX, int chunkZ,
                long version, byte[] compressed, @Nullable UUID targetPlayer) {
            int partCount = Math.max(1, (compressed.length + MAX_PART_BYTES - 1) / MAX_PART_BYTES);
            if (partCount > MAX_PARTS) {
                throw new IllegalArgumentException("Compressed IsoChunkShell exceeds max sync size: " + compressed.length);
            }
            List<IsoDeltaPayload> out = new ArrayList<>(partCount);
            for (int i = 0; i < partCount; i++) {
                int from = i * MAX_PART_BYTES;
                int to = Math.min(compressed.length, from + MAX_PART_BYTES);
                out.add(new IsoDeltaPayload(dimensionId, chunkX, chunkZ, version, i, partCount,
                        Arrays.copyOfRange(compressed, from, to), targetPlayer));
            }
            return out;
        }

        @Override
        public Type<IsoDeltaPayload> type() {
            return TYPE;
        }
    }
}
