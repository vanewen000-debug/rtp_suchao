package com.susuper.javahub.service;

public class PlaybackItem {

    private long id;
    private long scheduleId;
    private int orderIndex;
    private String itemType;
    private Long promoVideoId;
    private int loopCount;
    private Long streamSourceId;
    private String startTime;
    private String transcodedPath;
    private String transcodeStatus;
    private String streamUrl;

    public long getId() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    public long getScheduleId() {
        return scheduleId;
    }

    public void setScheduleId(long scheduleId) {
        this.scheduleId = scheduleId;
    }

    public int getOrderIndex() {
        return orderIndex;
    }

    public void setOrderIndex(int orderIndex) {
        this.orderIndex = orderIndex;
    }

    public String getItemType() {
        return itemType;
    }

    public void setItemType(String itemType) {
        this.itemType = itemType;
    }

    public Long getPromoVideoId() {
        return promoVideoId;
    }

    public void setPromoVideoId(Long promoVideoId) {
        this.promoVideoId = promoVideoId;
    }

    public int getLoopCount() {
        return loopCount;
    }

    public void setLoopCount(int loopCount) {
        this.loopCount = loopCount;
    }

    public Long getStreamSourceId() {
        return streamSourceId;
    }

    public void setStreamSourceId(Long streamSourceId) {
        this.streamSourceId = streamSourceId;
    }

    public String getStartTime() {
        return startTime;
    }

    public void setStartTime(String startTime) {
        this.startTime = startTime;
    }

    public String getTranscodedPath() {
        return transcodedPath;
    }

    public void setTranscodedPath(String transcodedPath) {
        this.transcodedPath = transcodedPath;
    }

    public String getTranscodeStatus() {
        return transcodeStatus;
    }

    public void setTranscodeStatus(String transcodeStatus) {
        this.transcodeStatus = transcodeStatus;
    }

    public String getStreamUrl() {
        return streamUrl;
    }

    public void setStreamUrl(String streamUrl) {
        this.streamUrl = streamUrl;
    }
}
