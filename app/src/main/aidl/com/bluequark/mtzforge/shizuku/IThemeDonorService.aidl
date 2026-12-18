package com.bluequark.mtzforge.shizuku;

interface IThemeDonorService {
    void destroy() = 16777114;
    String listDonors(String backupDirPath) = 1;
    String applyIconsToDonor(String localId, String sourceMtzPath, String backupDirPath) = 2;
    String restoreDonorIcons(String localId, String backupDirPath) = 3;
}
