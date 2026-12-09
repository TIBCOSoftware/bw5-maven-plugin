package com.tibco.bw.maven.plugin.imagecheck.image;

import java.util.ArrayList;
import java.util.List;

/** A plugin or adapter contribution found in {@code /app/artifacts/contribs/<name>}. */
public final class Contribution {

    public final String name;
    public final String tag;
    public final String imageId;
    public final boolean adapter;
    /** Adapter name the start-up script derives from the image id ({@code APP_ADAPTER_NAME}). */
    public final String adapterName;
    public final List<String> zips = new ArrayList<>();
    public final boolean supplementRequired;
    public final List<String> supplementFiles = new ArrayList<>();

    public Contribution(String name, String tag, String imageId, boolean adapter, String adapterName,
            boolean supplementRequired) {
        this.name = name;
        this.tag = tag;
        this.imageId = imageId;
        this.adapter = adapter;
        this.adapterName = adapterName;
        this.supplementRequired = supplementRequired;
    }
}
