package com.example.psbill.core

import androidx.core.content.FileProvider

/** Own class so it can sit next to the properties module's FileProvider (one manifest entry per class name). */
class ReportFileProvider : FileProvider()
