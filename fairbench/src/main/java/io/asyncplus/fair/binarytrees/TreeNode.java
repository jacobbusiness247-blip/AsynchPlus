package io.asyncplus.fair.binarytrees;

/** Benchmarks Game binary-trees node: leaves are allocated like interior nodes. */
public final class TreeNode {
    final TreeNode left;
    final TreeNode right;

    TreeNode(TreeNode left, TreeNode right) {
        this.left = left;
        this.right = right;
    }

    public static TreeNode bottomUp(int depth) {
        return depth > 0 ? new TreeNode(bottomUp(depth - 1), bottomUp(depth - 1)) : new TreeNode(null, null);
    }

    public int check() {
        return left == null ? 1 : 1 + left.check() + right.check();
    }
}
