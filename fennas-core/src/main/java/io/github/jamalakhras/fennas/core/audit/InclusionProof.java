package io.github.jamalakhras.fennas.core.audit;

import java.util.Base64;
import java.util.List;

public record InclusionProof(int index, int size, String encoding, String leafHash, List<String> path, String root) {

    public InclusionProof {
        if (size < 1) {
            throw new IllegalArgumentException("size must be at least 1");
        }
        if (index < 0 || index >= size) {
            throw new IllegalArgumentException("index must be from 0 to " + (size - 1));
        }
        try {
            Base64.getDecoder().decode(encoding);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("encoding must be base64", e);
        }
        Digests.requireSha256("leafHash", leafHash);
        Digests.requireSha256("root", root);
        path = List.copyOf(path);
        for (String step : path) {
            Digests.requireSha256("path", step);
        }
    }

    public static InclusionProof of(List<? extends AuditRecord> batch, int index) {
        if (index < 0 || index >= batch.size()) {
            throw new IllegalArgumentException("index must be from 0 to " + (batch.size() - 1));
        }
        MerkleTree tree = new MerkleTree(hashes(batch));
        return at(batch.get(index), index, tree, tree.root());
    }

    static InclusionProof at(AuditRecord record, int index, MerkleTree tree, String root) {
        byte[] encoding = Encoding.of(record);
        MerkleTree.Branch branch = tree.branch(index);
        return new InclusionProof(
                index,
                tree.size(),
                Base64.getEncoder().encodeToString(encoding),
                branch.leafHash(),
                branch.path(),
                root);
    }

    public static List<String> leafHashes(List<? extends AuditRecord> batch) {
        return hashes(batch).stream().map(Digests.HEX::formatHex).toList();
    }

    public boolean verifies() {
        byte[] hash = MerkleTree.leafHash(Base64.getDecoder().decode(encoding));
        if (!Digests.HEX.formatHex(hash).equals(leafHash)) {
            return false;
        }
        int fn = index;
        int sn = size - 1;
        byte[] reached = hash;
        for (String step : path) {
            if (sn == 0) {
                return false;
            }
            byte[] sibling = Digests.HEX.parseHex(step);
            if ((fn & 1) == 1 || fn == sn) {
                reached = MerkleTree.node(sibling, reached);
                while ((fn & 1) == 0 && fn != 0) {
                    fn >>= 1;
                    sn >>= 1;
                }
            } else {
                reached = MerkleTree.node(reached, sibling);
            }
            fn >>= 1;
            sn >>= 1;
        }
        return sn == 0 && Digests.HEX.formatHex(reached).equals(root);
    }

    static List<byte[]> hashes(List<? extends AuditRecord> batch) {
        return batch.stream()
                .map(record -> MerkleTree.leafHash(Encoding.of(record)))
                .toList();
    }
}
