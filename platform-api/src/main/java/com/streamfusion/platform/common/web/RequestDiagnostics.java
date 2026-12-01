package com.streamfusion.platform.common.web;

/** HTTP request attributes shared by the entry filters and diagnostic observers. */
public final class RequestDiagnostics {
    public static final String ERROR_CODE = RequestDiagnostics.class.getName() + ".code";
    public static final String REASON = RequestDiagnostics.class.getName() + ".reason";
    public static final String EXCEPTION = RequestDiagnostics.class.getName() + ".exception";

    public static final String AUTHENTICATED_ACTOR = RequestDiagnostics.class.getName() + ".actor";

    private RequestDiagnostics() {}
}
