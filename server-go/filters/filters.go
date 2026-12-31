package filters

import (
	"math"
)

type XPixel struct {
	Red   uint32
	Green uint32
	Blue  uint32
	Alpha uint32
}

type Image struct {
	Pixels [][]XPixel
	Width  int
	Height int
}


func BytesToImage(data []byte, w, h int) Image {
	pixels := make([][]XPixel, w)
	for i := 0; i < w; i++ {
		pixels[i] = make([]XPixel, h)
	}

	for x := 0; x < w; x++ {
		for y := 0; y < h; y++ {
			offset := (y*w + x) * 4
			if offset+3 < len(data) {
				pixels[x][y] = XPixel{
					Red:   uint32(data[offset]),
					Green: uint32(data[offset+1]),
					Blue:  uint32(data[offset+2]),
					Alpha: uint32(data[offset+3]),
				}
			}
		}
	}
	return Image{Pixels: pixels, Width: w, Height: h}
}

func ImageToBytes(img Image) []byte {
	data := make([]byte, img.Width*img.Height*4)
	for x := 0; x < img.Width; x++ {
		for y := 0; y < img.Height; y++ {
			offset := (y*img.Width + x) * 4
			p := img.Pixels[x][y]
			data[offset] = byte(p.Red)
			data[offset+1] = byte(p.Green)
			data[offset+2] = byte(p.Blue)
			data[offset+3] = byte(p.Alpha)
		}
	}
	return data
}

func ApplyGrayscale(data []byte, w, h int) {
	for i := 0; i < len(data); i += 4 {
		r := data[i]
		g := data[i+1]
		b := data[i+2]
		
		avg := uint8((uint16(r) + uint16(g) + uint16(b)) / 3)
		
		data[i]   = avg
		data[i+1] = avg
		data[i+2] = avg
		
	}
}


func ApplyPencil(data []byte, w, h int) []byte {
	
	img := BytesToImage(data, w, h)
	blurred := gaussianFilterLogic(img, 3, 1.0)
	res := sobelFilterLogic(blurred, -1, true)
	return ImageToBytes(res)
}


func gaussianFilterLogic(in_img Image, kernelSize int, sigma float64) Image {
	kernel := make([][]float64, kernelSize)
	kernelOffset := kernelSize / 2
	sum := 0.0

	for x := 0; x < kernelSize; x++ {
		kernel[x] = make([]float64, kernelSize)
		for y := 0; y < kernelSize; y++ {
			fx, fy := float64(x-kernelOffset), float64(y-kernelOffset)
			val := (1.0 / (2 * math.Pi * sigma * sigma)) * math.Exp(-(fx*fx+fy*fy)/(2*sigma*sigma))
			kernel[x][y] = val
			sum += val
		}
	}
	for x := 0; x < kernelSize; x++ {
		for y := 0; y < kernelSize; y++ {
			kernel[x][y] /= sum
		}
	}

	out_pxls := make([][]XPixel, in_img.Width)
	for i := 0; i < in_img.Width; i++ {
		out_pxls[i] = make([]XPixel, in_img.Height)
	}

	for x := 0; x < in_img.Width; x++ {
		for y := 0; y < in_img.Height; y++ {
			var r, g, b float64
			for kx := 0; kx < kernelSize; kx++ {
				for ky := 0; ky < kernelSize; ky++ {
					ix, iy := x+kx-kernelOffset, y+ky-kernelOffset
					if ix >= 0 && ix < in_img.Width && iy >= 0 && iy < in_img.Height {
						p := in_img.Pixels[ix][iy]
						w := kernel[kx][ky]
						r += float64(p.Red) * w
						g += float64(p.Green) * w
						b += float64(p.Blue) * w
					}
				}
			}
			out_pxls[x][y] = XPixel{uint32(r), uint32(g), uint32(b), 255}
		}
	}
	return Image{Pixels: out_pxls, Width: in_img.Width, Height: in_img.Height}
}

func sobelFilterLogic(in_img Image, threshold int32, invert bool) Image {
    gX := [3][3]int{{-1, 0, 1}, {-2, 0, 2}, {-1, 0, 1}}
    gY := [3][3]int{{-1, -2, -1}, {0, 0, 0}, {1, 2, 1}}

    out_pxls := make([][]XPixel, in_img.Width)
    for i := range out_pxls {
        out_pxls[i] = make([]XPixel, in_img.Height)
    }

    for x := 0; x < in_img.Width; x++ {
        for y := 0; y < in_img.Height; y++ {
            var s1, s2 float64
            for dy := -1; dy <= 1; dy++ {
                for dx := -1; dx <= 1; dx++ {
                    px, py := x+dx, y+dy
                    if px >= 0 && px < in_img.Width && py >= 0 && py < in_img.Height {
                        r := float64(in_img.Pixels[px][py].Red)
                        s1 += r * float64(gX[dy+1][dx+1])
                        s2 += r * float64(gY[dy+1][dx+1]) 
                    }
                }
            }
            mag := math.Sqrt(s1*s1 + s2*s2)
            val := int32(mag)
            
            if threshold != -1 {
                if val >= threshold {
                    val = 255
                } else {
                    val = 0
                }
            } else {
                if val > 255 {
                    val = 255
                }
            }
            
            if invert {
                val = 255 - val
            }
            
            out_pxls[x][y] = XPixel{
                Red:   uint32(val),
                Green: uint32(val),
                Blue:  uint32(val),
                Alpha: in_img.Pixels[x][y].Alpha, 
            }
        }
    }
    return Image{Pixels: out_pxls, Width: in_img.Width, Height: in_img.Height}
}