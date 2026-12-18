/*-------------------------------------------------------------------------
 *
 *
 * Copyright (c) 2024, Myron Scott  <myron@weaverdb.org>
 *
 * All rights reserved.
 * Use of this source code is governed by a BSD-style
 * license that can be found in the LICENSE file.
 *
 *-------------------------------------------------------------------------
 */

package org.weaverdb.android;

import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Minimal reader for the ustar archive bundled as dbhome.tar. Handles regular
 * files and directories only, which is all scripts/regen-dbhome.sh produces.
 */
final class TarReader {
    private static final int BLOCK = 512;

    static final class Entry {
        final String name;
        final long size;
        final boolean directory;

        Entry(String name, long size, boolean directory) {
            this.name = name;
            this.size = size;
            this.directory = directory;
        }
    }

    private final InputStream in;
    private long remaining;   // unread bytes of the current entry
    private long padding;     // bytes after the entry up to the block boundary

    TarReader(InputStream in) {
        this.in = in;
    }

    /** Moves to the next entry, skipping any unread data, or returns null at the end. */
    Entry next() throws IOException {
        skipFully(remaining + padding);
        remaining = 0;
        padding = 0;
        byte[] header = new byte[BLOCK];
        if (!readBlock(header) || header[0] == 0) {
            return null;
        }
        String name = field(header, 0, 100);
        String prefix = field(header, 345, 155);
        if (!prefix.isEmpty()) {
            name = prefix + "/" + name;
        }
        String sizeField = field(header, 124, 12).trim();
        long size = sizeField.isEmpty() ? 0 : Long.parseLong(sizeField, 8);
        char type = (char) header[156];
        boolean directory = type == '5' || name.endsWith("/");
        if (!directory && type != '0' && type != 0) {
            throw new IOException("unsupported tar entry type '" + type + "' for " + name);
        }
        remaining = directory ? 0 : size;
        padding = directory ? 0 : (BLOCK - size % BLOCK) % BLOCK;
        return new Entry(name, size, directory);
    }

    /** Stream over the data of the current entry; closing it does not close the archive. */
    InputStream data() {
        return new FilterInputStream(in) {
            @Override
            public int read() throws IOException {
                if (remaining <= 0) {
                    return -1;
                }
                int b = in.read();
                if (b < 0) {
                    throw new EOFException("truncated tar entry");
                }
                remaining--;
                return b;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (remaining <= 0) {
                    return -1;
                }
                int n = in.read(b, off, (int) Math.min(len, remaining));
                if (n < 0) {
                    throw new EOFException("truncated tar entry");
                }
                remaining -= n;
                return n;
            }

            @Override
            public long skip(long n) throws IOException {
                long skipped = in.skip(Math.min(n, remaining));
                remaining -= skipped;
                return skipped;
            }

            @Override
            public int available() throws IOException {
                return (int) Math.min(in.available(), remaining);
            }

            @Override
            public void close() {
            }
        };
    }

    private boolean readBlock(byte[] block) throws IOException {
        int off = 0;
        while (off < block.length) {
            int n = in.read(block, off, block.length - off);
            if (n < 0) {
                if (off == 0) {
                    return false;
                }
                throw new EOFException("truncated tar header");
            }
            off += n;
        }
        return true;
    }

    private void skipFully(long n) throws IOException {
        byte[] buf = new byte[BLOCK];
        while (n > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, n));
            if (r < 0) {
                throw new EOFException("truncated tar entry");
            }
            n -= r;
        }
    }

    private static String field(byte[] header, int off, int len) {
        int end = off;
        while (end < off + len && header[end] != 0) {
            end++;
        }
        return new String(header, off, end - off, StandardCharsets.US_ASCII);
    }
}
