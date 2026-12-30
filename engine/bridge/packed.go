package bridge

import (
	"errors"
	"io"
	"os"

	"github.com/klauspost/compress/zstd"
	"github.com/nwaples/rardecode/v2"
)

// Unzstd descomprime un Zstandard en dest, que no debe existir. Se corta si pasa de limit bytes.
func Unzstd(path, dest string, limit int64) (err error) {
	defer func() {
		if p := recover(); p != nil {
			err = errors.New("el archivo está dañado o no se admite")
		}
	}()
	rarBytes.Store(0)
	rarCancel.Store(false)
	in, err := os.Open(path)
	if err != nil {
		return err
	}
	defer func() { _ = in.Close() }()
	// El tope de memoria evita que un archivo hecho a propósito cierre la app.
	z, err := zstd.NewReader(in, zstd.WithDecoderConcurrency(1), zstd.WithDecoderMaxWindow(128<<20))
	if err != nil {
		return errors.New("el archivo está dañado o no se admite")
	}
	defer z.Close()
	out, err := os.OpenFile(dest, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600)
	if err != nil {
		return err
	}
	n, err := io.Copy(rarWriter{out}, io.LimitReader(z, limit+1))
	if e := out.Close(); err == nil {
		err = e
	}
	if err == nil && n > limit {
		err = errors.New("No queda espacio en el dispositivo")
	}
	if err != nil {
		_ = os.Remove(dest)
		if !rarCancel.Load() && n <= limit {
			return errors.New("el archivo está dañado o incompleto")
		}
	}
	return err
}

// TestRar lee enteros los archivos de un RAR sin escribir nada.
func TestRar(path, password string) (err error) {
	defer func() {
		if p := recover(); p != nil {
			err = errors.New("el RAR está dañado")
		}
	}()
	rarBytes.Store(0)
	rarCancel.Store(false)
	var opts []rardecode.Option
	if password != "" {
		opts = append(opts, rardecode.Password(password))
	}
	r, err := rardecode.OpenReader(path, opts...)
	if err != nil {
		return rarError(err)
	}
	defer func() { _ = r.Close() }()
	encrypted, files := false, 0
	for {
		h, err := r.Next()
		if errors.Is(err, io.EOF) {
			return nil
		}
		if err != nil {
			if password != "" && files == 0 {
				return errors.New(RarPassword)
			}
			return rarError(err)
		}
		files++
		encrypted = encrypted || h.Encrypted || h.HeaderEncrypted
		if h.IsDir || !h.Mode().IsRegular() {
			continue
		}
		if _, err := io.Copy(rarDiscard{}, r); err != nil {
			if encrypted && !rarCancel.Load() && isRarError(err) {
				return errors.New(RarPassword)
			}
			return rarError(err)
		}
	}
}

type rarDiscard struct{}

func (rarDiscard) Write(p []byte) (int, error) {
	if rarCancel.Load() {
		return 0, errors.New("cancelado")
	}
	rarBytes.Add(int64(len(p)))
	return len(p), nil
}
