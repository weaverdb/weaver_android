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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

public class DBHomeUnpackTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void unpacksBundledTemplate() throws Exception {
        Path home = tmp.getRoot().toPath();
        DBHome.unpackDBHome(home);

        // Every entry in the archive must exist on disk with the recorded size.
        int files = 0;
        try (InputStream is = DBHome.class.getResourceAsStream("/dbhome.tar")) {
            assertNotNull("dbhome.tar resource", is);
            TarReader tar = new TarReader(is);
            TarReader.Entry e;
            while ((e = tar.next()) != null) {
                Path p = home.resolve(e.name);
                if (e.directory) {
                    assertTrue(e.name, Files.isDirectory(p));
                } else {
                    assertTrue(e.name, Files.isRegularFile(p));
                    assertEquals(e.name, e.size, Files.size(p));
                    files++;
                }
            }
        }
        assertTrue(files > 0);
        assertTrue(Files.isDirectory(home.resolve("dbhome/base/template1")));
        String engine = DBHome.bundledEngine();
        assertNotNull(engine);
        assertTrue(engine, engine.matches("[0-9a-f]{40}"));
        assertEquals(engine, DBHome.installedEngine(home));
    }

    @Test
    public void deleteTreeRemovesInstall() throws Exception {
        Path home = tmp.getRoot().toPath();
        DBHome.unpackDBHome(home);
        DBHome.deleteTree(home.resolve("dbhome"));
        assertFalse(Files.exists(home.resolve("dbhome")));
        assertTrue(Files.exists(home));
    }
}
