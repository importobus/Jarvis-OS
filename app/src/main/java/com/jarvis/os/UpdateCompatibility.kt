package com.jarvis.os

/** Fail closed; exact current signer set, no guessed key lineage, no downgrade/reinstall. */
object UpdateCompatibility {
    fun validate(installedPackage:String, candidatePackage:String, installedCode:Long, candidateCode:Long,
                 installedSigners:Set<String>, candidateSigners:Set<String>):String? = when {
        candidatePackage != installedPackage -> "رفض: معرّف الحزمة مختلف"
        installedSigners.isEmpty() || candidateSigners.isEmpty() -> "رفض: لا يمكن قراءة شهادة التوقيع"
        installedSigners != candidateSigners -> "رفض: شهادة التوقيع مختلفة. لا تحذف النسخة الحالية قبل حفظ بياناتك."
        candidateCode <= installedCode -> "رفض: الإصدار الجديد ($candidateCode) ليس أعلى من المثبت ($installedCode)"
        else -> null
    }
}
