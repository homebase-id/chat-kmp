package id.homebase.core.camera

import platform.AVFoundation.AVCapturePhoto
import platform.AVFoundation.AVCapturePhotoCaptureDelegateProtocol
import platform.AVFoundation.AVCapturePhotoOutput
import platform.AVFoundation.fileDataRepresentation
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.darwin.NSObject

internal class PhotoCaptureDelegate(
    private val onFinished: (PhotoCaptureDelegate, NSData?, NSError?) -> Unit,
) : NSObject(), AVCapturePhotoCaptureDelegateProtocol {
    override fun captureOutput(output: AVCapturePhotoOutput, didFinishProcessingPhoto: AVCapturePhoto, error: NSError?) {
        onFinished(this, if (error == null) didFinishProcessingPhoto.fileDataRepresentation() else null, error)
    }
}
