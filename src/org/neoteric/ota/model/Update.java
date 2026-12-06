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

import org.neoteric.ota.util.InstallFailure;
import org.neoteric.ota.util.PackageVerifier;

import java.io.File;

public class Update extends UpdateBase implements UpdateInfo {

    public static final String LOCAL_ID = "local";

    private UpdateStatus mStatus = UpdateStatus.UNKNOWN;
    private File mFile;
    private PackageVerifier.Failure mVerificationFailure;
    private InstallFailure mInstallFailure;

    public Update() {
    }

    public Update(UpdateInfo update) {
        super(update);
        mStatus = update.getStatus();
        mFile = update.getFile();
        if (update instanceof Update) {
            Update src = (Update) update;
            mVerificationFailure = src.mVerificationFailure;
            mInstallFailure = src.mInstallFailure;
        }
    }

    @Override
    public UpdateStatus getStatus() {
        return mStatus;
    }

    public void setStatus(UpdateStatus status) {
        mStatus = status;
    }

    @Override
    public File getFile() {
        return mFile;
    }

    public void setFile(File file) {
        mFile = file;
    }

    public PackageVerifier.Failure getVerificationFailure() {
        return mVerificationFailure;
    }

    public void setVerificationFailure(PackageVerifier.Failure failure) {
        mVerificationFailure = failure;
    }

    public InstallFailure getInstallFailure() {
        return mInstallFailure;
    }

    public void setInstallFailure(InstallFailure failure) {
        mInstallFailure = failure;
    }
}
