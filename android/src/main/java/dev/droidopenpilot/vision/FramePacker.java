package dev.droidopenpilot.vision;

import android.graphics.Rect;
import android.media.Image;
import android.util.Size;
import java.nio.ByteBuffer;

/** Two physical camera outputs or two different crops of one monocular image. */
final class FramePacker {
    private final Projection[] projections = new Projection[2];
    private final Size[] sizes = new Size[2];
    final Alignment alignment = new Alignment();
    private Alignment.Angles angles;

    private void updateMap() {
        Alignment.Angles next = alignment.get();
        if (angles != null && (angles.pitch != next.pitch || angles.yaw != next.yaw)) {
            sizes[0] = sizes[1] = null;
        }
        angles = next;
    }

    final byte[] bytes = new byte[2 * Projection.FRAME];

    void camera(Image main, Image wide, StereoCamera.Lens[] lenses) {
        updateMap();
        pack(0, main, lenses[0]);
        pack(1, wide == null ? main : wide, lenses[lenses.length - 1]);
    }

    void video(Image image) {
        updateMap();
        pack(0, image, null);
        pack(1, image, null);
    }

    private void pack(int index, Image image, StereoCamera.Lens lens) {
        Rect crop = image.getCropRect();
        Size size = new Size(crop.width(), crop.height());
        if (!size.equals(sizes[index])) {
            sizes[index] = size;
            // Dashcam fallback assumptions are also used in replay.py.
            double focal = lens == null ? size.getWidth() * .66 : lens.focal(size);
            projections[index] = new Projection(index == 1, size.getWidth(), size.getHeight(), focal,
                    lens == null ? .60 : .50, angles.yaw, angles.pitch);
        }
        Image.Plane[] planes = image.getPlanes();
        for (int p = 0; p < 3; p++) {
            int step = p == 0 ? 1 : 2;
            int row = planes[p].getRowStride(), pixel = planes[p].getPixelStride();
            ByteBuffer source = planes[p].getBuffer().duplicate();
            source.position(source.position() + crop.top / step * row + crop.left / step * pixel);
            projections[index].pack(p, source, row, pixel, bytes, index * Projection.FRAME);
        }
    }
}
