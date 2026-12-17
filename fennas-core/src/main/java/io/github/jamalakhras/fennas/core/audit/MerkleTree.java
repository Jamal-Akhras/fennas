package io.github.jamalakhras.fennas.core.audit;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

final class MerkleTree {

    private static final byte[] LEAF = {0};
    private static final byte[] NODE = {1};

    private final int size;
    private final byte[][] hashes;

    MerkleTree(List<byte[]> leafHashes) {
        size = leafHashes.size();
        hashes = new byte[size == 0 ? 1 : 2 * size - 1][];
        if (size == 0) {
            hashes[0] = Digests.sha256();
        } else {
            build(leafHashes, 0, size, 0);
        }
    }

    private byte[] build(List<byte[]> leaves, int start, int count, int offset) {
        if (count == 1) {
            hashes[offset] = leaves.get(start).clone();
        } else {
            int split = split(count);
            hashes[offset] = node(
                    build(leaves, start, split, offset + 1),
                    build(leaves, start + split, count - split, offset + 2 * split));
        }
        return hashes[offset];
    }

    static byte[] leafHash(byte[] data) {
        return Digests.sha256(LEAF, data);
    }

    static byte[] root(List<byte[]> leafHashes) {
        if (leafHashes.isEmpty()) {
            return Digests.sha256();
        }
        if (leafHashes.size() == 1) {
            return leafHashes.getFirst();
        }
        int split = split(leafHashes.size());
        return node(root(leafHashes.subList(0, split)), root(leafHashes.subList(split, leafHashes.size())));
    }

    static byte[] node(byte[] left, byte[] right) {
        return Digests.sha256(NODE, left, right);
    }

    int size() {
        return size;
    }

    String root() {
        return Digests.HEX.formatHex(hashes[0]);
    }

    Branch branch(int index) {
        Objects.checkIndex(index, size);
        List<String> path = new ArrayList<>();
        String leaf = branch(index, size, 0, path);
        return new Branch(leaf, path);
    }

    private String branch(int index, int count, int offset, List<String> path) {
        if (count == 1) {
            return Digests.HEX.formatHex(hashes[offset]);
        }
        int split = split(count);
        // In preorder the left subtree occupies 2 * split - 1 slots.
        int left = offset + 1;
        int right = offset + 2 * split;
        if (index < split) {
            String leaf = branch(index, split, left, path);
            path.add(Digests.HEX.formatHex(hashes[right]));
            return leaf;
        }
        String leaf = branch(index - split, count - split, right, path);
        path.add(Digests.HEX.formatHex(hashes[left]));
        return leaf;
    }

    private static int split(int count) {
        return Integer.highestOneBit(count - 1);
    }

    record Branch(String leafHash, List<String> path) {}
}
