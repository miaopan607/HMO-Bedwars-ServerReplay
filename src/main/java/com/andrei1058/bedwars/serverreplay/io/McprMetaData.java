package com.andrei1058.bedwars.serverreplay.io;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * ReplayMod 官方 metaData.json 数据模型（Protocol 47 / fileFormatVersion 14）。
 */
public final class McprMetaData {

    public static final String FILE_FORMAT = "MCPR";
    public static final int FILE_FORMAT_VERSION = 14;
    public static final int PROTOCOL_1_8 = 47;

    private boolean singleplayer = false;
    private String serverName;
    private String customServerName;
    private int duration;
    private long date;
    private String mcversion;
    private String fileFormat = FILE_FORMAT;
    private int fileFormatVersion = FILE_FORMAT_VERSION;
    private int protocol = PROTOCOL_1_8;
    private String generator;
    private int selfId = -1;
    private List<String> players = new ArrayList<>();

    public McprMetaData() {
    }

    public McprMetaData(String serverName, String customServerName, String mcVersion, String generator, long dateMillis) {
        this.serverName = serverName;
        this.customServerName = customServerName;
        this.mcversion = mcVersion;
        this.generator = generator;
        this.date = dateMillis;
    }

    public boolean isSingleplayer() {
        return singleplayer;
    }

    public void setSingleplayer(boolean singleplayer) {
        this.singleplayer = singleplayer;
    }

    public String getServerName() {
        return serverName;
    }

    public void setServerName(String serverName) {
        this.serverName = serverName;
    }

    public String getCustomServerName() {
        return customServerName;
    }

    public void setCustomServerName(String customServerName) {
        this.customServerName = customServerName;
    }

    public int getDuration() {
        return duration;
    }

    public void setDuration(int duration) {
        this.duration = Math.max(0, duration);
    }

    public long getDate() {
        return date;
    }

    public void setDate(long date) {
        this.date = date;
    }

    public String getMcversion() {
        return mcversion;
    }

    public void setMcversion(String mcversion) {
        this.mcversion = mcversion;
    }

    public String getFileFormat() {
        return fileFormat;
    }

    public int getFileFormatVersion() {
        return fileFormatVersion;
    }

    public int getProtocol() {
        return protocol;
    }

    public String getGenerator() {
        return generator;
    }

    public void setGenerator(String generator) {
        this.generator = generator;
    }

    public int getSelfId() {
        return selfId;
    }

    public void setSelfId(int selfId) {
        this.selfId = selfId;
    }

    public List<String> getPlayers() {
        return players;
    }

    public void setPlayers(Collection<String> playerUuids) {
        Set<String> unique = new LinkedHashSet<>(playerUuids);
        this.players = new ArrayList<>(unique);
    }
}
