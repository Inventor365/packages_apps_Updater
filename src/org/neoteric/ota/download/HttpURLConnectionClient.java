/*
 * Copyright (C) 2017-2022 The LineageOS Project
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
package org.neoteric.ota.download;

import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class HttpURLConnectionClient implements DownloadClient {

    private static final String TAG = "HttpURLConnectionClient";
    private static final int MAX_REDIRECTS = 10;
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 30000;

    private final File mDestination;
    private final DownloadClient.ProgressListener mProgressListener;
    private final DownloadClient.DownloadCallback mCallback;
    private final boolean mUseDuplicateLinks;
    private HttpURLConnection mClient;
    private DownloadThread mDownloadThread;

    HttpURLConnectionClient(String url, File destination,
                            DownloadClient.ProgressListener progressListener,
                            DownloadClient.DownloadCallback callback,
                            boolean useDuplicateLinks) throws IOException {
        mClient = (HttpURLConnection) new URL(url).openConnection();
        setExtraHeaders(mClient);
        mDestination = destination;
        mProgressListener = progressListener;
        mCallback = callback;
        mUseDuplicateLinks = useDuplicateLinks;
    }

    private static boolean isSuccessCode(int statusCode) {
        return (statusCode / 100) == 2;
    }

    private static boolean isRedirectCode(int statusCode) {
        return (statusCode / 100) == 3;
    }

    private static boolean isPartialContentCode(int statusCode) {
        return statusCode == 206;
    }

    private static void setExtraHeaders(HttpURLConnection client) {
        client.setRequestProperty("User-Agent", "org.neoteric.ota");
        client.setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0");
        client.setRequestProperty("Pragma", "no-cache");
        client.setRequestProperty("Accept-Encoding", "identity");
        client.setUseCaches(false);
        client.setConnectTimeout(CONNECT_TIMEOUT_MS);
        client.setReadTimeout(READ_TIMEOUT_MS);
    }

    @Override
    public synchronized void start() {
        if (mDownloadThread != null) {
            Log.e(TAG, "Already downloading");
            return;
        }
        downloadFileInternalCommon(false);
    }

    @Override
    public synchronized void resume() {
        if (mDownloadThread != null) {
            Log.e(TAG, "Already downloading");
            return;
        }
        downloadFileResumeInternal();
    }

    @Override
    public synchronized void cancel() {
        if (mDownloadThread == null) {
            Log.e(TAG, "Not downloading");
            return;
        }
        mDownloadThread.interrupt();
        mDownloadThread = null;
    }

    private void downloadFileResumeInternal() {
        if (!mDestination.exists()) {
            mCallback.onFailure(false);
            return;
        }
        long offset = mDestination.length();
        mClient.setRequestProperty("Range", "bytes=" + offset + "-");
        downloadFileInternalCommon(true);
    }

    private void downloadFileInternalCommon(boolean resume) {
        if (mDownloadThread != null) {
            Log.wtf(TAG, "Already downloading");
            return;
        }
        mDownloadThread = new DownloadThread(resume);
        mDownloadThread.start();
    }

    public class Headers implements DownloadClient.Headers {
        @Override
        public String get(String name) {
            return mClient.getHeaderField(name);
        }
    }

    private class DownloadThread extends Thread {

        private final boolean mResume;
        private long mTotalBytes = 0;
        private long mTotalBytesRead = 0;
        private long mCurSampleBytes = 0;
        private long mLastMillis = 0;
        private long mSpeed = -1;
        private long mEta = -1;

        private DownloadThread(boolean resume) {
            mResume = resume;
        }

        private void calculateSpeed(boolean justResumed) {
            final long millis = SystemClock.elapsedRealtime();
            if (justResumed) {
                mLastMillis = millis;
                mSpeed = -1;
                mCurSampleBytes = mTotalBytesRead;
                return;
            }
            final long delta = millis - mLastMillis;
            if (delta > 500) {
                final long curSpeed = ((mTotalBytesRead - mCurSampleBytes) * 1000) / delta;
                if (mSpeed == -1) {
                    mSpeed = curSpeed;
                } else {
                    mSpeed = ((mSpeed * 3) + curSpeed) / 4;
                }
                mLastMillis = millis;
                mCurSampleBytes = mTotalBytesRead;
            }
        }

        private void calculateEta() {
            if (mSpeed > 0) {
                mEta = (mTotalBytes - mTotalBytesRead) / mSpeed;
            }
        }

        private void changeClientUrl(URL newUrl) throws IOException {
            String range = mClient.getRequestProperty("Range");
            mClient.disconnect();
            mClient = (HttpURLConnection) newUrl.openConnection();
            setExtraHeaders(mClient);
            if (range != null) {
                mClient.setRequestProperty("Range", range);
            }
        }

        private void followRedirects() throws IOException {
            class DuplicateLink {
                private final String mUrl;
                private final int mPriority;
                private DuplicateLink(String url, int priority) {
                    mUrl = url;
                    mPriority = priority;
                }
            }

            PriorityQueue<DuplicateLink> duplicates = null;
            int redirects = 0;

            while (isRedirectCode(mClient.getResponseCode())) {
                if (redirects++ >= MAX_REDIRECTS) {
                    throw new IOException("Too many redirects");
                }
                if (mUseDuplicateLinks) {
                    for (Map.Entry<String, List<String>> entry : mClient.getHeaderFields().entrySet()) {
                        if ("Link".equalsIgnoreCase(entry.getKey())) {
                            if (duplicates == null) {
                                duplicates = new PriorityQueue<>(entry.getValue().size(),
                                        Comparator.comparingInt(d -> d.mPriority));
                            }
                            String regex = "(?i)<(.+)>\\s*;\\s*rel=duplicate(?:.*pri=([0-9]+).*|.*)?";
                            Pattern pattern = Pattern.compile(regex);
                            for (String field : entry.getValue()) {
                                Matcher matcher = pattern.matcher(field);
                                if (matcher.matches()) {
                                    String url = matcher.group(1);
                                    String pri = matcher.group(2);
                                    int priority = pri != null ? Integer.parseInt(pri) : 999999;
                                    duplicates.add(new DuplicateLink(url, priority));
                                }
                            }
                        }
                    }
                }

                String location = mClient.getHeaderField("Location");
                if (location == null || location.isEmpty()) {
                    throw new IOException("Redirect without Location header");
                }

                URL nextUrl = new URL(mClient.getURL(), location);
                while (true) {
                    try {
                        changeClientUrl(nextUrl);
                        mClient.setInstanceFollowRedirects(false);
                        mClient.connect();
                        int code = mClient.getResponseCode();
                        if (isRedirectCode(code) || isSuccessCode(code)) {
                            break;
                        }
                        throw new IOException("Server replied with " + code);
                    } catch (IOException e) {
                        if (duplicates != null && !duplicates.isEmpty()) {
                            DuplicateLink link = duplicates.poll();
                            if (link != null) {
                                nextUrl = new URL(link.mUrl);
                                Log.w(TAG, "Falling back to duplicate link " + link.mUrl, e);
                                continue;
                            }
                        }
                        throw e;
                    }
                }
            }
        }

        @Override
        public void run() {
            boolean justResumed = false;
            try {
                mClient.setInstanceFollowRedirects(false);
                mClient.connect();
                int responseCode = mClient.getResponseCode();

                if (isRedirectCode(responseCode)) {
                    followRedirects();
                    responseCode = mClient.getResponseCode();
                }

                mCallback.onResponse(new Headers());

                if (mResume && isPartialContentCode(responseCode)) {
                    justResumed = true;
                    mTotalBytesRead = mDestination.length();
                    Log.d(TAG, "The server fulfilled the partial content request");
                } else if (mResume || !isSuccessCode(responseCode)) {
                    Log.e(TAG, "The server replied with code " + responseCode);
                    mCallback.onFailure(isInterrupted());
                    return;
                }

                long expectedLength = mClient.getContentLengthLong();
                long sessionBytesRead = 0;

                try (
                        InputStream inputStream = mClient.getInputStream();
                        OutputStream outputStream = new FileOutputStream(mDestination, mResume)
                ) {
                    mTotalBytes = expectedLength >= 0 ? expectedLength + mTotalBytesRead : -1;
                    byte[] b = new byte[8192];
                    int count;
                    while (!isInterrupted() && (count = inputStream.read(b)) > 0) {
                        outputStream.write(b, 0, count);
                        sessionBytesRead += count;
                        mTotalBytesRead += count;
                        calculateSpeed(justResumed);
                        calculateEta();
                        justResumed = false;
                        if (mProgressListener != null) {
                            mProgressListener.update(mTotalBytesRead, mTotalBytes, mSpeed, mEta);
                        }
                    }
                    if (mProgressListener != null) {
                        mProgressListener.update(mTotalBytesRead, mTotalBytes, mSpeed, mEta);
                    }

                    outputStream.flush();

                    if (isInterrupted()) {
                        mCallback.onFailure(true);
                    } else if (expectedLength >= 0 && sessionBytesRead != expectedLength) {
                        Log.e(TAG, "Truncated stream: got " + sessionBytesRead
                                + " of " + expectedLength + " bytes");
                        mCallback.onFailure(false);
                    } else {
                        mCallback.onSuccess();
                    }
                }
            } catch (IOException e) {
                Log.e(TAG, "Error downloading file", e);
                mCallback.onFailure(isInterrupted());
            } finally {
                mClient.disconnect();
                synchronized (HttpURLConnectionClient.this) {
                    if (mDownloadThread == this) {
                        mDownloadThread = null;
                    }
                }
            }
        }
    }
}
