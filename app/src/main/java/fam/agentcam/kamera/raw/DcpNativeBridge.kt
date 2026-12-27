package fam.agentcam.kamera.raw

object DcpNativeBridge {
    init {
        System.loadLibrary("my-native-lib")
    }

    external fun parseDcpToJson(filePath: String): String

    external fun decodeBigTableToJson(encodedTable: String): String

    external fun solveToneCurve(points: FloatArray, sampleCount: Int): FloatArray
}
