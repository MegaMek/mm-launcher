/*
 * Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
 *
 * This file is part of MegaMek Launcher.
 *
 * MegaMek Launcher is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License (GPL),
 * version 3 or (at your option) any later version,
 * as published by the Free Software Foundation.
 *
 * MegaMek Launcher is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * A copy of the GPL should have been included with this project;
 * if not, see <https://www.gnu.org/licenses/>.
 *
 * NOTICE: The MegaMek organization is a non-profit group of volunteers
 * creating free software for the BattleTech community.
 *
 * MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
 * of The Topps Company, Inc. All Rights Reserved.
 *
 * Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
 * InMediaRes Productions, LLC.
 *
 * MechWarrior Copyright Microsoft Corporation. MegaMek was created under
 * Microsoft's "Game Content Usage Rules"
 * <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
 * affiliated with Microsoft.
 */

package org.megamek.launcher.release;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.List;
import java.util.Map;

public interface ReleaseTransport {
    Response get(URI uri, String accept) throws IOException, InterruptedException;

    /**
     * Asks for the body from {@code offset} on, to continue an interrupted download. A server that
     * honours the request answers 206 with a {@code Content-Range}; a transport or server that
     * cannot answers 200 with the whole body, so callers must check the status and start over.
     */
    default Response getFrom(URI uri, String accept, long offset)
            throws IOException, InterruptedException {
        return get(uri, accept);
    }

    /**
     * A view that always asks the source instead of reusing shared metadata, for the final checks
     * that must see a withdrawn or replaced release before anything is downloaded or applied.
     */
    default ReleaseTransport fresh() {
        return this;
    }

    record Response(int status, Map<String, List<String>> headers, InputStream body)
            implements AutoCloseable {
        public Response {
            headers = Map.copyOf(headers);
        }
        public String firstHeader(String name) {
            return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name))
                    .flatMap(e -> e.getValue().stream()).findFirst().orElse(null);
        }
        @Override public void close() throws IOException { body.close(); }
    }
}
