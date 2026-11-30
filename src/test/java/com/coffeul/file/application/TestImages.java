package com.coffeul.file.application;

/** 형식 판별에 필요한 앞부분만 가진 가짜 사진 바이트. */
public final class TestImages {

    private TestImages() {
    }

    public static byte[] jpeg() {
        return padded(new int[]{0xFF, 0xD8, 0xFF, 0xE0}, 64);
    }

    public static byte[] png() {
        return padded(new int[]{0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A}, 64);
    }

    public static byte[] webp() {
        return padded(new int[]{'R', 'I', 'F', 'F', 0x24, 0, 0, 0, 'W', 'E', 'B', 'P'}, 64);
    }

    public static byte[] gif() {
        return padded(new int[]{'G', 'I', 'F', '8', '9', 'a'}, 64);
    }

    public static byte[] jpegOfSize(int size) {
        return padded(new int[]{0xFF, 0xD8, 0xFF, 0xE0}, size);
    }

    private static byte[] padded(int[] head, int size) {
        byte[] bytes = new byte[Math.max(size, head.length)];
        for (int i = 0; i < head.length; i++) {
            bytes[i] = (byte) head[i];
        }
        return bytes;
    }
}
