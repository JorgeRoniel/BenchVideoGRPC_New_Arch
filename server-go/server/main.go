package main

import (
	"bytes"
	"flag"
	"fmt"
	"image"
	"image/draw"
	"image/jpeg"
	"io"
	"log"
	"net"
	"runtime"
	"sync"
	"sync/atomic"
	"time"

	"google.golang.org/grpc"

	"github.com/miguelfariasdev/tcc/filters"
	videopb "github.com/miguelfariasdev/tcc/proto"
)

var (
	port = flag.Int("port", 50051, "Porta do servidor gRPC")
	workers = flag.Int("workers", runtime.NumCPU(), "Numero de workers paralelos")
	queueCapacity = flag.Int("queue", 10, "Capacidade da fila de frames")
)

type videoFilterServer struct {
	videopb.UnimplementedVideoFilterServer
	workerCount int
	queueCapacity int
}

func (s *videoFilterServer) Process(stream videopb.VideoFilter_ProcessServer) error {
	log.Println("Iniciando processamento com", s.workerCount, "workers...")

	jobs := make(chan *videopb.VideoChunk, s.queueCapacity)

	var wg sync.WaitGroup
	var sendMutex sync.Mutex
	var totalCpuDurationNs int64

	for i := 0; i < s.workerCount; i++ {
		wg.Add(1)

		go func(workerID int) {
			defer wg.Done()

			for chunk := range jobs {
				data := chunk.GetData()
				if len(data) == 0 {
					continue
				}

				startFrame := time.Now()

				img, err := jpeg.Decode(bytes.NewReader(data))
				if err != nil {
					log.Printf("Worker %d falhou ao decodificar frame %d", workerID, chunk.GetFrameIndex())
                    continue
				}

				bounds := img.Bounds()
				largura, altura := bounds.Dx(), bounds.Dy()
				rgba := image.NewRGBA(bounds)
				draw.Draw(rgba, bounds, img, image.Point{0, 0}, draw.Src)

				switch chunk.GetFilter() {
                case videopb.FilterType_GRAYSCALE:
                    filters.ApplyGrayscale(rgba.Pix, largura, altura)
                case videopb.FilterType_PENCIL:
                    processedData := filters.ApplyPencil(rgba.Pix, largura, altura)
                    copy(rgba.Pix, processedData)
                default:
                    filters.ApplyGrayscale(rgba.Pix, largura, altura)
                }

				var buf bytes.Buffer
                jpeg.Encode(&buf, rgba, &jpeg.Options{Quality: 75})

				// --- FIM CRONÔMETRO FRAME ---
                duration := time.Since(startFrame).Nanoseconds()
                
                // Soma segura (Atômica) para evitar condição de corrida entre workers
                atomic.AddInt64(&totalCpuDurationNs, duration)

                response := &videopb.ProcessedChunk{
                    Data:                   buf.Bytes(),
                    Largura:                int32(largura),
                    Altura:                 int32(altura),
                    Fmt:                    "JPEG",
                    FrameIndex:             chunk.GetFrameIndex(),
                    Eof:                    false,
                    ServerProcessingTimeMs: 0,
                }

				// O GARGALO DE SAÍDA: Lock para enviar com segurança!
                sendMutex.Lock()
                err = stream.Send(response)
                sendMutex.Unlock()

                if err != nil {
                    log.Printf("Worker %d erro ao enviar: %v", workerID, err)
                }
			}
		}(i)
	}

	// ==============================================================
    // O BOSS (Recebendo os frames da rede)
    // ==============================================================
    var streamErr error

	for {
		chunk, err := stream.Recv()

		if err == io.EOF || (chunk != nil && chunk.GetEof()) {
			break // O cliente terminou de enviar
		}

		if err != nil {
			streamErr = err
			break // Deu problema na rede
		}

		// Joga na fila! Se a fila (buffer do channel) estiver cheia, 
        // a execução pausa aqui, gerando Backpressure na rede.
        jobs <- chunk
	}	
	// ==============================================================
	// SHUTDOWN GRACIOSO (O Final do Expediente)
	// ==============================================================
	
	// 1. Fechamos a fila. Isso avisa aos Workers: "Não tem mais carga, 
	// processem o que sobrou no buffer e podem ir para casa".
	close(jobs)

	// 2. O Boss senta e espera até o último Worker bater o ponto de saída.
	wg.Wait()

	// 3. Tudo terminado! Preparamos o pacote final.
    if streamErr == nil {
        finalTimeMs := atomic.LoadInt64(&totalCpuDurationNs) / time.Millisecond.Nanoseconds()
        log.Printf("Processamento concluído. Enviando Tempo Total: %d ms", finalTimeMs)

        sendMutex.Lock()
        streamErr = stream.Send(&videopb.ProcessedChunk{
            Eof:                    true,
            ServerProcessingTimeMs: finalTimeMs,
        })
        sendMutex.Unlock()
    }

    return streamErr
}

func main() {
	flag.Parse()

	lis, err := net.Listen("tcp", fmt.Sprintf("0.0.0.0:%d", *port))
	if err != nil {
		log.Fatalf("Falha ao escutar porta: %v", err)
	}

	s := grpc.NewServer(
		grpc.MaxRecvMsgSize(50*1024*1024),
		grpc.MaxSendMsgSize(50*1024*1024),
	)

	srv := &videoFilterServer{
		workerCount: *workers,
		queueCapacity: *queueCapacity,
	}

	videopb.RegisterVideoFilterServer(s, srv)

	log.Printf("Servidor Go pronto na porta :%d", *port)

	if err := s.Serve(lis); err != nil {
		log.Fatalf("Falha ao servir: %v", err)
	}
}
