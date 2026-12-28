package io.github.jamalakhras.fennas.core.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MerkleTreeTest {

    private static final List<byte[]> RFC_6962_LEAVES = List.of(
            new byte[0],
            new byte[] {0x00},
            new byte[] {0x10},
            new byte[] {0x20, 0x21},
            new byte[] {0x30, 0x31},
            new byte[] {0x40, 0x41, 0x42, 0x43},
            bytes(0x50, 8),
            bytes(0x60, 16));

    @ParameterizedTest
    @CsvSource({
        "0, e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
        "1, 6e340b9cffb37a989ca544e6bb780a2c78901d3fb33738768511a30617afa01d",
        "2, fac54203e7cc696cf0dfcb42c92a1d9dbaf70ad9e621f4bd8d98662f00e3c125",
        "3, aeb6bcfe274b70a14fb067a5e5578264db0fa9b51af5e0ba159158f329e06e77",
        "4, d37ee418976dd95753c1c73862b9398fa2a2cf9b4ff0fdfe8b30cd95209614b7",
        "5, 4e3bbb1f7b478dcfe71fb631631519a3bca12c9aefca1612bfce4c13a86264d4",
        "6, 76e67dadbcdf1e10e1b74ddc608abd2f98dfb16fbce75277b5232a127f2087ef",
        "7, ddb89be403809e325750d3d263cd78929c2942b7942a34b77e122c9594a74c8c",
        "8, 5dc9da79a70659a9ad559cb701ded9a2ab9d823aad2f4960cfe370eff4604328"
    })
    void matchesTheRfc6962TestVectorsAndEveryPathLeadsToThem(int size, String root) {
        List<byte[]> leafHashes = hashes(size);
        MerkleTree tree = new MerkleTree(leafHashes);
        assertThat(Digests.HEX.formatHex(MerkleTree.root(leafHashes))).isEqualTo(root);
        assertThat(tree.root()).isEqualTo(root);
        for (int index = 0; index < size; index++) {
            MerkleTree.Branch branch = tree.branch(index);
            byte[] reached = Digests.HEX.parseHex(branch.leafHash());
            assertThat(reached).isEqualTo(leafHashes.get(index));
            int fn = index;
            int sn = size - 1;
            for (String step : branch.path()) {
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

            assertThat(Digests.HEX.formatHex(reached)).isEqualTo(root);
        }
    }

    @Test
    void givesAnEmptyPathForOneLeaf() {
        assertThat(new MerkleTree(hashes(1)).branch(0).path()).isEmpty();
    }

    @Test
    void givesTheOtherLeafForTwo() {
        List<byte[]> leafHashes = hashes(2);

        MerkleTree tree = new MerkleTree(leafHashes);
        assertThat(tree.branch(0).path()).containsExactly(Digests.HEX.formatHex(leafHashes.get(1)));
        assertThat(tree.branch(1).path()).containsExactly(Digests.HEX.formatHex(leafHashes.get(0)));
    }

    @Test
    void cachesAnImmutableCopyOfLeafAndSubtreeHashes() {
        List<byte[]> leafHashes = hashes(7);
        MerkleTree tree = new MerkleTree(leafHashes);
        MerkleTree.Branch branch = tree.branch(6);

        leafHashes.get(6)[0] ^= 1;
        branch.path().clear();

        assertThat(tree.branch(6).leafHash()).isEqualTo(branch.leafHash());
        assertThat(tree.branch(6).path()).hasSize(2);
    }

    @Property
    void changesWhenAnyLeafChanges(
            @ForAll @IntRange(min = 1, max = 300) int size, @ForAll @IntRange(min = 0, max = 299) int changed) {
        List<byte[]> leafHashes = new ArrayList<>(IntStream.range(0, size)
                .mapToObj(i -> MerkleTree.leafHash(new byte[] {(byte) i, (byte) (i >> 8)}))
                .toList());
        byte[] root = MerkleTree.root(leafHashes);

        leafHashes.set(changed % size, MerkleTree.leafHash(new byte[] {-1, -1, -1}));

        assertThat(MerkleTree.root(leafHashes)).isNotEqualTo(root);
    }

    private static List<byte[]> hashes(int size) {
        return RFC_6962_LEAVES.subList(0, size).stream()
                .map(MerkleTree::leafHash)
                .toList();
    }

    private static byte[] bytes(int first, int count) {
        byte[] bytes = new byte[count];
        for (int i = 0; i < count; i++) {
            bytes[i] = (byte) (first + i);
        }
        return bytes;
    }
}
