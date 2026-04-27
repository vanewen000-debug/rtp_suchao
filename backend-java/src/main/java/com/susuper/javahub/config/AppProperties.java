package com.susuper.javahub.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private String env;
    private String jwtSecret;
    private String dbPath;
    private String uploadDir;
    private String transcodeDir;
    private String srsHost;
    private String srsRtmpPort;
    private String srsApiPort;
    private String ffmpegBin;
    private String ffprobeBin;
    private int transcodeConcurrency;
    private String transcodeResolution;
    private String transcodeFps;
    private String transcodeGop;
    private String transcodeAudioBitrate;
    private String transcodeAudioRate;
    private int ffmpegMaxRetries;
    private int ffmpegRetryDelaySeconds;
    private String smsApiUrl;
    private String smsApiKey;
    private String smsSuperAdminPhones;
    private String adminInitialPassword;

    public String getSrsRtmpBase() {
        return "rtmp://" + srsHost + ":" + srsRtmpPort;
    }

    public String getEnv() {
        return env;
    }

    public void setEnv(String env) {
        this.env = env;
    }

    public String getJwtSecret() {
        return jwtSecret;
    }

    public void setJwtSecret(String jwtSecret) {
        this.jwtSecret = jwtSecret;
    }

    public String getDbPath() {
        return dbPath;
    }

    public void setDbPath(String dbPath) {
        this.dbPath = dbPath;
    }

    public String getUploadDir() {
        return uploadDir;
    }

    public void setUploadDir(String uploadDir) {
        this.uploadDir = uploadDir;
    }

    public String getTranscodeDir() {
        return transcodeDir;
    }

    public void setTranscodeDir(String transcodeDir) {
        this.transcodeDir = transcodeDir;
    }

    public String getSrsHost() {
        return srsHost;
    }

    public void setSrsHost(String srsHost) {
        this.srsHost = srsHost;
    }

    public String getSrsRtmpPort() {
        return srsRtmpPort;
    }

    public void setSrsRtmpPort(String srsRtmpPort) {
        this.srsRtmpPort = srsRtmpPort;
    }

    public String getSrsApiPort() {
        return srsApiPort;
    }

    public void setSrsApiPort(String srsApiPort) {
        this.srsApiPort = srsApiPort;
    }

    public String getFfmpegBin() {
        return ffmpegBin;
    }

    public void setFfmpegBin(String ffmpegBin) {
        this.ffmpegBin = ffmpegBin;
    }

    public String getFfprobeBin() {
        return ffprobeBin;
    }

    public void setFfprobeBin(String ffprobeBin) {
        this.ffprobeBin = ffprobeBin;
    }

    public int getTranscodeConcurrency() {
        return transcodeConcurrency;
    }

    public void setTranscodeConcurrency(int transcodeConcurrency) {
        this.transcodeConcurrency = transcodeConcurrency;
    }

    public String getTranscodeResolution() {
        return transcodeResolution;
    }

    public void setTranscodeResolution(String transcodeResolution) {
        this.transcodeResolution = transcodeResolution;
    }

    public String getTranscodeFps() {
        return transcodeFps;
    }

    public void setTranscodeFps(String transcodeFps) {
        this.transcodeFps = transcodeFps;
    }

    public String getTranscodeGop() {
        return transcodeGop;
    }

    public void setTranscodeGop(String transcodeGop) {
        this.transcodeGop = transcodeGop;
    }

    public String getTranscodeAudioBitrate() {
        return transcodeAudioBitrate;
    }

    public void setTranscodeAudioBitrate(String transcodeAudioBitrate) {
        this.transcodeAudioBitrate = transcodeAudioBitrate;
    }

    public String getTranscodeAudioRate() {
        return transcodeAudioRate;
    }

    public void setTranscodeAudioRate(String transcodeAudioRate) {
        this.transcodeAudioRate = transcodeAudioRate;
    }

    public int getFfmpegMaxRetries() {
        return ffmpegMaxRetries;
    }

    public void setFfmpegMaxRetries(int ffmpegMaxRetries) {
        this.ffmpegMaxRetries = ffmpegMaxRetries;
    }

    public int getFfmpegRetryDelaySeconds() {
        return ffmpegRetryDelaySeconds;
    }

    public void setFfmpegRetryDelaySeconds(int ffmpegRetryDelaySeconds) {
        this.ffmpegRetryDelaySeconds = ffmpegRetryDelaySeconds;
    }

    public String getSmsApiUrl() {
        return smsApiUrl;
    }

    public void setSmsApiUrl(String smsApiUrl) {
        this.smsApiUrl = smsApiUrl;
    }

    public String getSmsApiKey() {
        return smsApiKey;
    }

    public void setSmsApiKey(String smsApiKey) {
        this.smsApiKey = smsApiKey;
    }

    public String getSmsSuperAdminPhones() {
        return smsSuperAdminPhones;
    }

    public void setSmsSuperAdminPhones(String smsSuperAdminPhones) {
        this.smsSuperAdminPhones = smsSuperAdminPhones;
    }

    public String getAdminInitialPassword() {
        return adminInitialPassword;
    }

    public void setAdminInitialPassword(String adminInitialPassword) {
        this.adminInitialPassword = adminInitialPassword;
    }
}
