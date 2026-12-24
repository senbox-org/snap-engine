/*
 * Copyright (C) 2024 by SkyWatch Space Applications Inc. http://www.skywatch.com
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, see http://www.gnu.org/licenses/
 */
package org.esa.snap.stac.internal;

import org.esa.snap.stac.StacComponent;
import org.json.simple.JSONObject;

import java.net.SocketTimeoutException;
import java.util.concurrent.CancellationException;

public class EstablishedModifiers {

    private static final int SIGN_MAX_ATTEMPTS = 6;
    // each one takes as long as the read timeout
    private static final int SIGN_MAX_TIMEOUTS = 2;
    private static final long SIGN_MAX_BACKOFF_MS = 30_000;

    public static DownloadModifier planetaryComputer() {
        return signer("https://planetarycomputer.microsoft.com/api/sas/v1/sign?href=");
    }

    static DownloadModifier signer(final String signingURL) {
        return input -> {
            Exception lastError = null;
            int timeouts = 0;
            for (int tryCount = 0; tryCount < SIGN_MAX_ATTEMPTS; tryCount++) {
                try {
                    JSONObject signedObject = StacComponent.getJSONFromURLStatic(signingURL + input, 1);
                    String expiry = (String) signedObject.get("msft:expiry");
                    if(expiry == null) {
                        return input;
                    }
                    return (String) signedObject.get("href");
                } catch (CancellationException e) {
                    throw e;
                } catch (Exception e) {
                    lastError = e;
                    if (e.getCause() instanceof StacComponent.PermanentHttpException
                            || e.getCause() instanceof SocketTimeoutException && ++timeouts >= SIGN_MAX_TIMEOUTS) {
                        break;
                    }
                    if (tryCount + 1 < SIGN_MAX_ATTEMPTS) {
                        try {
                            // Planetary can throw 429 too many requests errors: exponential backoff, capped
                            Cancellation.sleep(Math.min(SIGN_MAX_BACKOFF_MS, 1000L << tryCount), "Signing");
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException(ex);
                        }
                    }
                }
            }
            throw new RuntimeException("Unable to sign " + input + ": " +
                    (lastError == null ? "" : lastError.getMessage()), lastError);
        };
    }

}
