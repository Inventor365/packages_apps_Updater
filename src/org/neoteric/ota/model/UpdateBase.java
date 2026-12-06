/*
 * Copyright (C) 2017 The LineageOS Project
 * Copyright (C) 2019 The PixelExperience Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.neoteric.ota.model;

public class UpdateBase implements UpdateBaseInfo {

    private String mName;
    private String mDownloadUrl;
    private String mDownloadId;
    private long mTimestamp;
    private String mVersion;
    private long mFileSize;
    private String mHash;
    private String mSha256;
    private String mOsPatchLevel;
    private int mOsSdkLevel;
    private String mMaintainer;
    private String mTelegram;
    private String mDonate;
    private String mForum;
    private String mChangelogUrl;

    UpdateBase() {
    }

    UpdateBase(UpdateBaseInfo update) {
        mName = update.getName();
        mDownloadUrl = update.getDownloadUrl();
        mDownloadId = update.getDownloadId();
        mTimestamp = update.getTimestamp();
        mVersion = update.getVersion();
        mFileSize = update.getFileSize();
        mHash = update.getHash();
        mSha256 = update.getSha256();
        mOsPatchLevel = update.getOsPatchLevel();
        mOsSdkLevel = update.getOsSdkLevel();
        mMaintainer = update.getMaintainer();
        mTelegram = update.getTelegram();
        mDonate = update.getDonate();
        mForum = update.getForum();
        mChangelogUrl = update.getChangelogUrl();
    }

    @Override
    public String getName() {
        return mName;
    }

    public void setName(String name) {
        mName = name;
    }

    @Override
    public String getDownloadId() {
        return mDownloadId;
    }

    public void setDownloadId(String downloadId) {
        mDownloadId = downloadId;
    }

    @Override
    public long getTimestamp() {
        return mTimestamp;
    }

    public void setTimestamp(long timestamp) {
        mTimestamp = timestamp;
    }

    @Override
    public String getVersion() {
        return mVersion;
    }

    public void setVersion(String version) {
        mVersion = version;
    }

    @Override
    public String getDownloadUrl() {
        return mDownloadUrl;
    }

    public void setDownloadUrl(String downloadUrl) {
        mDownloadUrl = downloadUrl;
    }

    @Override
    public long getFileSize() {
        return mFileSize;
    }

    public void setFileSize(long fileSize) {
        mFileSize = fileSize;
    }

    @Override
    public String getHash() {
        return mHash;
    }

    public void setHash(String hash) {
        mHash = hash;
    }

    @Override
    public String getSha256() {
        return mSha256;
    }

    public void setSha256(String sha256) {
        mSha256 = sha256;
    }

    @Override
    public String getOsPatchLevel() {
        return mOsPatchLevel;
    }

    public void setOsPatchLevel(String osPatchLevel) {
        mOsPatchLevel = osPatchLevel;
    }

    @Override
    public int getOsSdkLevel() {
        return mOsSdkLevel;
    }

    public void setOsSdkLevel(int osSdkLevel) {
        mOsSdkLevel = osSdkLevel;
    }

    @Override
    public String getMaintainer() {
        return mMaintainer;
    }

    public void setMaintainer(String maintainer) {
        mMaintainer = maintainer;
    }

    @Override
    public String getTelegram() {
        return mTelegram;
    }

    public void setTelegram(String telegram) {
        mTelegram = telegram;
    }

    @Override
    public String getDonate() {
        return mDonate;
    }

    public void setDonate(String donate) {
        mDonate = donate;
    }

    @Override
    public String getForum() {
        return mForum;
    }

    public void setForum(String forum) {
        mForum = forum;
    }

    @Override
    public String getChangelogUrl() {
        return mChangelogUrl;
    }

    public void setChangelogUrl(String changelogUrl) {
        mChangelogUrl = changelogUrl;
    }
}
