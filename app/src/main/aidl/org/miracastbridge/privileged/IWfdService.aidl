package org.miracastbridge.privileged;

interface IWfdService {
    // Transaction code reserved by Shizuku for stopping the process.
    void destroy() = 16777114;

    /** Returns null on success, otherwise what went wrong. */
    String enableSourceMode() = 1;
}
