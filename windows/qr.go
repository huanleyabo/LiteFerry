package main

import (
	"fmt"
	"strings"
)

var (
	qrDataCwM    = []int{0, 16, 28, 44, 64, 86, 108}
	qrEcCwM      = []int{0, 10, 16, 26, 18, 24, 16}
	qrNumBlocksM = []int{0, 1, 1, 1, 2, 2, 4}
	qrAlignPos   = [][]int{
		{}, {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34},
	}
)

func GenerateQRSVG(text string) string {
	matrix, err := encodeQRMatrix(text)
	if err != nil {
		return ""
	}
	n := len(matrix)
	quiet := 4
	total := n + quiet*2
	var b strings.Builder
	fmt.Fprintf(&b, `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 %d %d" shape-rendering="crispEdges">`, total, total)
	b.WriteString(`<rect width="100%" height="100%" fill="#FFFFFF"/>`)
	b.WriteString(`<path fill="#111113" d="`)
	for y := 0; y < n; y++ {
		for x := 0; x < n; x++ {
			if matrix[y][x] {
				fmt.Fprintf(&b, "M%d,%dh1v1h-1z", x+quiet, y+quiet)
			}
		}
	}
	b.WriteString(`"/></svg>`)
	return b.String()
}

func encodeQRMatrix(text string) ([][]bool, error) {
	data := []byte(text)
	version := -1
	for v := 1; v <= 6; v++ {
		if 4+8+len(data)*8 <= qrDataCwM[v]*8 {
			version = v
			break
		}
	}
	if version == -1 {
		return nil, fmt.Errorf("qr text too long")
	}

	totalDataBytes := qrDataCwM[version]
	dataCodewords := make([]byte, totalDataBytes)
	bitPos := 0
	bitPos = qrAppendBits(dataCodewords, bitPos, 0b0100, 4)
	bitPos = qrAppendBits(dataCodewords, bitPos, len(data), 8)
	for _, b := range data {
		bitPos = qrAppendBits(dataCodewords, bitPos, int(b), 8)
	}
	totalBits := totalDataBytes * 8
	remTerm := totalBits - bitPos
	if remTerm > 4 {
		remTerm = 4
	}
	bitPos = qrAppendBits(dataCodewords, bitPos, 0, remTerm)
	for bitPos%8 != 0 {
		bitPos++
	}
	padBytes := []int{0xEC, 0x11}
	padIdx := 0
	for bitPos < totalBits {
		bitPos = qrAppendBits(dataCodewords, bitPos, padBytes[padIdx&1], 8)
		padIdx++
	}

	numBlocks := qrNumBlocksM[version]
	ecLen := qrEcCwM[version]
	blockDataLen := totalDataBytes / numBlocks
	dataBlocks := make([][]byte, numBlocks)
	ecBlocks := make([][]byte, numBlocks)
	rsGen := qrRSGenPoly(ecLen)

	for i := 0; i < numBlocks; i++ {
		dataBlocks[i] = make([]byte, blockDataLen)
		copy(dataBlocks[i], dataCodewords[i*blockDataLen:(i+1)*blockDataLen])
		ecBlocks[i] = qrRSRemainder(dataBlocks[i], rsGen)
	}

	finalCodewords := make([]byte, 0, totalDataBytes+numBlocks*ecLen)
	for i := 0; i < blockDataLen; i++ {
		for b := 0; b < numBlocks; b++ {
			finalCodewords = append(finalCodewords, dataBlocks[b][i])
		}
	}
	for i := 0; i < ecLen; i++ {
		for b := 0; b < numBlocks; b++ {
			finalCodewords = append(finalCodewords, ecBlocks[b][i])
		}
	}

	size := version*4 + 17
	modules := make([][]bool, size)
	isFunc := make([][]bool, size)
	for i := 0; i < size; i++ {
		modules[i] = make([]bool, size)
		isFunc[i] = make([]bool, size)
	}

	qrDrawFinder(modules, isFunc, 0, 0)
	qrDrawFinder(modules, isFunc, size-7, 0)
	qrDrawFinder(modules, isFunc, 0, size-7)

	for i := 8; i < size-8; i++ {
		qrSetFunc(modules, isFunc, i, 6, i%2 == 0)
		qrSetFunc(modules, isFunc, 6, i, i%2 == 0)
	}
	for _, r := range qrAlignPos[version] {
		for _, c := range qrAlignPos[version] {
			if isFunc[r][c] {
				continue
			}
			for dy := -2; dy <= 2; dy++ {
				for dx := -2; dx <= 2; dx++ {
					ax, ay := dx, dy
					if ax < 0 {
						ax = -ax
					}
					if ay < 0 {
						ay = -ay
					}
					m := ax
					if ay > m {
						m = ay
					}
					qrSetFunc(modules, isFunc, c+dx, r+dy, m != 1)
				}
			}
		}
	}
	for i := 0; i <= 8; i++ {
		if i != 6 {
			isFunc[8][i] = true
			isFunc[i][8] = true
		}
	}
	for i := 0; i < 8; i++ {
		isFunc[8][size-1-i] = true
		if i < 7 {
			isFunc[size-1-i][8] = true
		}
	}
	qrSetFunc(modules, isFunc, 8, size-8, true)

	bitIdx := 0
	totalCodeBits := len(finalCodewords) * 8
	upward := true
	for right := size - 1; right >= 1; right -= 2 {
		if right == 6 {
			right = 5
		}
		for vert := 0; vert < size; vert++ {
			y := vert
			if upward {
				y = size - 1 - vert
			}
			for j := 0; j < 2; j++ {
				x := right - j
				if !isFunc[y][x] {
					bit := false
					if bitIdx < totalCodeBits {
						bit = ((finalCodewords[bitIdx>>3] >> (7 - (bitIdx & 7))) & 1) != 0
						bitIdx++
					}
					modules[y][x] = bit
				}
			}
		}
		upward = !upward
	}

	bestMask := 0
	bestPenalty := 1 << 30
	for mask := 0; mask < 8; mask++ {
		qrApplyMask(modules, isFunc, mask)
		qrDrawFormatBits(modules, mask)
		p := qrPenaltyScore(modules)
		if p < bestPenalty {
			bestPenalty = p
			bestMask = mask
		}
		qrApplyMask(modules, isFunc, mask)
	}
	qrApplyMask(modules, isFunc, bestMask)
	qrDrawFormatBits(modules, bestMask)
	return modules, nil
}

func qrAppendBits(buf []byte, bitPos, val, length int) int {
	for i := length - 1; i >= 0; i-- {
		if ((val >> i) & 1) != 0 {
			buf[bitPos>>3] |= byte(1 << (7 - (bitPos & 7)))
		}
		bitPos++
	}
	return bitPos
}

func qrSetFunc(m, f [][]bool, x, y int, dark bool) {
	if y >= 0 && y < len(m) && x >= 0 && x < len(m) {
		m[y][x] = dark
		f[y][x] = true
	}
}

func qrDrawFinder(m, f [][]bool, ox, oy int) {
	for dy := -1; dy <= 7; dy++ {
		for dx := -1; dx <= 7; dx++ {
			x, y := ox+dx, oy+dy
			if x < 0 || x >= len(m) || y < 0 || y >= len(m) {
				continue
			}
			dark := dx >= 0 && dx <= 6 && dy >= 0 && dy <= 6 &&
				(dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx >= 2 && dx <= 4 && dy >= 2 && dy <= 4))
			qrSetFunc(m, f, x, y, dark)
		}
	}
}

func qrApplyMask(m, f [][]bool, mask int) {
	size := len(m)
	for y := 0; y < size; y++ {
		for x := 0; x < size; x++ {
			if f[y][x] {
				continue
			}
			var inv bool
			switch mask {
			case 0:
				inv = (x+y)%2 == 0
			case 1:
				inv = y%2 == 0
			case 2:
				inv = x%3 == 0
			case 3:
				inv = (x+y)%3 == 0
			case 4:
				inv = (x/3+y/2)%2 == 0
			case 5:
				inv = (x*y)%2+(x*y)%3 == 0
			case 6:
				inv = ((x*y)%2+(x*y)%3)%2 == 0
			default:
				inv = ((x+y)%2+(x*y)%3)%2 == 0
			}
			if inv {
				m[y][x] = !m[y][x]
			}
		}
	}
}

func qrDrawFormatBits(m [][]bool, mask int) {
	data := (0b00 << 3) | mask
	rem := data
	for i := 0; i < 10; i++ {
		rem = (rem << 1) ^ (((rem >> 9) & 1) * 0x537)
	}
	bits := ((data << 10) | rem) ^ 0x5412
	size := len(m)
	for i := 0; i <= 5; i++ {
		m[8][i] = ((bits >> (14 - i)) & 1) != 0
	}
	m[8][7] = ((bits >> 8) & 1) != 0
	m[8][8] = ((bits >> 7) & 1) != 0
	m[7][8] = ((bits >> 6) & 1) != 0
	for i := 9; i < 15; i++ {
		m[14-i][8] = ((bits >> (14 - i)) & 1) != 0
	}
	for i := 0; i < 8; i++ {
		m[8][size-1-i] = ((bits >> i) & 1) != 0
	}
	for i := 8; i < 15; i++ {
		m[size-15+i][8] = ((bits >> i) & 1) != 0
	}
	m[size-8][8] = true
}

func qrPenaltyScore(m [][]bool) int {
	n := len(m)
	score := 0
	for y := 0; y < n; y++ {
		run := 1
		for x := 1; x < n; x++ {
			if m[y][x] == m[y][x-1] {
				run++
				if run == 5 {
					score += 3
				} else if run > 5 {
					score++
				}
			} else {
				run = 1
			}
		}
	}
	for x := 0; x < n; x++ {
		run := 1
		for y := 1; y < n; y++ {
			if m[y][x] == m[y-1][x] {
				run++
				if run == 5 {
					score += 3
				} else if run > 5 {
					score++
				}
			} else {
				run = 1
			}
		}
	}
	for y := 0; y < n-1; y++ {
		for x := 0; x < n-1; x++ {
			if m[y][x] == m[y][x+1] && m[y][x] == m[y+1][x] && m[y][x] == m[y+1][x+1] {
				score += 3
			}
		}
	}
	return score
}

func qrGFMul(x, y int) int {
	z := 0
	for i := 7; i >= 0; i-- {
		z = (z << 1) ^ ((z >> 7) * 0x11D)
		z ^= ((y >> i) & 1) * x
	}
	return z
}

func qrRSGenPoly(degree int) []int {
	poly := make([]int, degree)
	poly[degree-1] = 1
	root := 1
	for i := 0; i < degree; i++ {
		for j := 0; j < degree; j++ {
			poly[j] = qrGFMul(poly[j], root)
			if j+1 < degree {
				poly[j] ^= poly[j+1]
			}
		}
		root = qrGFMul(root, 0x02)
	}
	return poly
}

func qrRSRemainder(data []byte, gen []int) []byte {
	degree := len(gen)
	rem := make([]int, degree)
	for _, b := range data {
		factor := int(b) ^ rem[0]
		copy(rem, rem[1:])
		rem[degree-1] = 0
		for j := 0; j < degree; j++ {
			rem[j] ^= qrGFMul(gen[j], factor)
		}
	}
	out := make([]byte, degree)
	for i := 0; i < degree; i++ {
		out[i] = byte(rem[i])
	}
	return out
}
